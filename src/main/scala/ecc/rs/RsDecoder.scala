package ecc.rs

import chisel3._
import chisel3.util._

/** What the decoder returns for one received word. */
class RsDecoded(code: RsCode) extends Bundle {

  /** The k data symbols, corrected. If the word is uncorrectable: the received data symbols, unchanged. */
  val data = Vec(code.k, UInt(code.m.W))

  /** Number of symbols that were corrected, 0 if the word was clean or uncorrectable. */
  val errors = UInt(log2Ceil(code.t + 1).W)

  /** The word has more wrong symbols than the code can correct and was left as it was. */
  val uncorrectable = Bool()
}

object RsState extends ChiselEnum {
  val idle, syndrome, bm, omega, chien, verify, done = Value
}

/** Reed-Solomon decoder with a ready/valid interface. One word at a time.
  *
  * A received word of n symbols goes in. The decoder works in stages, each with its
  * own registers, controlled by a state machine:
  *
  *  1. syndrome: 2t syndromes S_j = r(alpha^(b+j)), all at once from the word register.
  *     All zero means the word is clean and the decoder is done.
  *  1. bm: Berlekamp-Massey in its inversionless form finds the error locator
  *     polynomial Lambda(x). One iteration per cycle, 2t cycles, no divider. The final
  *     degree L is the number of errors; more than t means uncorrectable.
  *  1. omega: the error evaluator Omega(x) = S(x) Lambda(x) mod x^2t in one cycle.
  *  1. chien: Chien search with Forney's formula, one position per cycle, n cycles. The
  *     registers hold Lambda_j alpha^(-ij) and Omega_j alpha^(-ij), so moving to the next
  *     position is one constant multiplication per coefficient. A root of Lambda is an
  *     error position. Its value is X^(-b) Omega(X^-1) / (X Lambda'(X^-1)), the single
  *     division is a table lookup.
  *  1. verify: the corrected word must have all syndromes zero, the number of roots must
  *     equal L and no root may have a zero derivative. Otherwise the word is reported
  *     uncorrectable and the original data is returned.
  *
  * Latency is about n + 2t + 4 cycles. The decoder takes a new word when it is idle.
  *
  * Like every Reed-Solomon decoder it cannot detect all patterns with more than t
  * wrong symbols: some are decoded to another valid code word.
  */
class RsDecoder(val code: RsCode) extends Module {
  import code._
  override def desiredName = s"RsDecoder_${n}_$k"

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(Vec(n, UInt(m.W))))
    val out = Decoupled(new RsDecoded(code))
  })

  private val lenW = log2Ceil(parity + 1) + 1
  private val rW = log2Ceil(parity) + 1
  private val posW = log2Ceil(n + 1) + 1

  private val state = RegInit(RsState.idle)
  private val orig = Reg(Vec(n, UInt(m.W))) // the received word, kept for the uncorrectable case
  private val word = Reg(Vec(n, UInt(m.W))) // the word being corrected
  private val synd = Reg(Vec(parity, UInt(m.W)))
  private val queue = Reg(Vec(parity, UInt(m.W))) // syndromes not yet used by Berlekamp-Massey
  private val window = Reg(Vec(t + 1, UInt(m.W))) // S_r, S_(r-1), ... S_(r-t) while iteration r runs
  private val lambda = Reg(Vec(t + 1, UInt(m.W)))
  private val prev = Reg(Vec(t + 1, UInt(m.W))) // the locator before the last change of length
  private val gamma = Reg(UInt(m.W))
  private val len = Reg(UInt(lenW.W))
  private val r = Reg(UInt(rW.W))
  private val lreg = Reg(Vec(t + 1, UInt(m.W))) // Lambda_j * alpha^(-i*j) at position i
  private val oreg = Reg(Vec(t, UInt(m.W))) // Omega_j * alpha^(-i*j) at position i
  private val xb = Reg(UInt(m.W)) // alpha^(-b*i)
  private val pos = Reg(UInt(posW.W))
  private val roots = Reg(UInt(posW.W))
  private val bad = RegInit(false.B)
  private val unc = RegInit(false.B)
  private val errs = RegInit(0.U(log2Ceil(t + 1).W))

  // syndromes of the word register, a network of constant multipliers and XORs
  private val syndromes = Seq.tabulate(parity) { j =>
    GfHardware.sum(gf, Seq.tabulate(n)(i => GfHardware.constMul(gf, gf.alphaPow((firstRoot + j) * i), word(i))))
  }

  // one iteration of Berlekamp-Massey, from the registers
  private val delta = GfHardware.sum(gf, Seq.tabulate(t + 1)(i => GfHardware.mul(gf, lambda(i), window(i))))
  private val lambdaNext = Seq.tabulate(t + 1) { i =>
    val scaled = GfHardware.mul(gf, gamma, lambda(i))
    if (i >= 1) scaled ^ GfHardware.mul(gf, delta, prev(i - 1)) else scaled
  }
  private val grow = delta =/= 0.U && Cat(len, 0.U(1.W)) <= r

  // the error evaluator
  private val omega = Seq.tabulate(t) { j =>
    GfHardware.sum(gf, Seq.tabulate(j + 1)(i => GfHardware.mul(gf, lambda(i), synd(j - i))))
  }

  // Chien search and Forney at the current position
  private val lambdaSum = GfHardware.sum(gf, lreg.toSeq)
  private val oddSum = GfHardware.sum(gf, Seq.tabulate(t + 1)(j => lreg(j)).zipWithIndex.filter(_._2 % 2 == 1).map(_._1))
  private val omegaSum = GfHardware.sum(gf, oreg.toSeq)
  private val errorValue = GfHardware.mul(gf, xb, GfHardware.mul(gf, omegaSum, GfHardware.inv(gf, oddSum)))

  io.in.ready := state === RsState.idle
  io.out.valid := state === RsState.done
  io.out.bits.data := VecInit((parity until n).map(i => Mux(unc, orig(i), word(i))))
  io.out.bits.errors := errs
  io.out.bits.uncorrectable := unc

  switch(state) {
    is(RsState.idle) {
      when(io.in.fire) {
        orig := io.in.bits
        word := io.in.bits
        state := RsState.syndrome
      }
    }
    is(RsState.syndrome) {
      for (j <- 0 until parity) synd(j) := syndromes(j)
      for (i <- 0 until parity - 1) queue(i) := syndromes(i + 1)
      queue(parity - 1) := 0.U
      for (i <- 0 to t) {
        window(i) := (if (i == 0) syndromes(0) else 0.U)
        lambda(i) := (if (i == 0) 1.U else 0.U)
        prev(i) := (if (i == 0) 1.U else 0.U)
      }
      gamma := 1.U
      len := 0.U
      r := 0.U
      when(syndromes.map(_ === 0.U).reduce(_ && _)) {
        unc := false.B
        errs := 0.U
        state := RsState.done
      }.otherwise {
        state := RsState.bm
      }
    }
    is(RsState.bm) {
      for (i <- 0 to t) {
        lambda(i) := lambdaNext(i)
        prev(i) := Mux(grow, lambda(i), if (i >= 1) prev(i - 1) else 0.U)
      }
      len := Mux(grow, (r + 1.U - len)(lenW - 1, 0), len)
      gamma := Mux(grow, delta, gamma)
      window(0) := queue(0)
      for (i <- 1 to t) window(i) := window(i - 1)
      for (i <- 0 until parity - 1) queue(i) := queue(i + 1)
      queue(parity - 1) := 0.U
      r := r + 1.U
      when(r === (parity - 1).U) {
        state := RsState.omega
      }
    }
    is(RsState.omega) {
      when(len > t.U) {
        unc := true.B
        errs := 0.U
        state := RsState.done
      }.otherwise {
        lreg := lambda
        for (j <- 0 until t) oreg(j) := omega(j)
        xb := 1.U
        pos := 0.U
        roots := 0.U
        bad := false.B
        state := RsState.chien
      }
    }
    is(RsState.chien) {
      when(lambdaSum === 0.U) {
        val index = pos(log2Ceil(n) - 1, 0)
        word(index) := word(index) ^ errorValue
        roots := roots + 1.U
        when(oddSum === 0.U) { bad := true.B }
      }
      for (j <- 0 to t) lreg(j) := GfHardware.constMul(gf, gf.alphaPow(-j), lreg(j))
      for (j <- 0 until t) oreg(j) := GfHardware.constMul(gf, gf.alphaPow(-j), oreg(j))
      xb := GfHardware.constMul(gf, gf.alphaPow(-firstRoot), xb)
      pos := pos + 1.U
      when(pos === (n - 1).U) {
        state := RsState.verify
      }
    }
    is(RsState.verify) {
      val failed = roots =/= len || bad || syndromes.map(_ =/= 0.U).reduce(_ || _)
      unc := failed
      errs := Mux(failed, 0.U, roots)
      state := RsState.done
    }
    is(RsState.done) {
      when(io.out.fire) {
        state := RsState.idle
      }
    }
  }
}

/** Generate Verilog for a Reed-Solomon encoder and decoder, e.g. `sbt "runMain ecc.rs.RsGen 4 2"`.
  *
  * The arguments are m (symbol size), t (symbols corrected) and optionally the first root.
  * The files are written to `generated/rs`.
  */
/** Options for the Verilog generation. */
object RsVerilog {

  /** firtool options for Verilog that Yosys and other open source tools can read (no local variables in blocks). */
  val yosysFriendly: Array[String] = Array("--lowering-options=disallowLocalVariables,disallowPackedArrays")
}

object RsGen extends App {
  val m = if (args.length > 0) args(0).toInt else 4
  val t = if (args.length > 1) args(1).toInt else 2
  val b = if (args.length > 2) args(2).toInt else 1
  val code = RsCode(m, t, b)
  println(code)
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(new RsEncoder(code), Array("--target-dir", "generated/rs"), RsVerilog.yosysFriendly)
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(new RsDecoder(code), Array("--target-dir", "generated/rs"), RsVerilog.yosysFriendly)
}
