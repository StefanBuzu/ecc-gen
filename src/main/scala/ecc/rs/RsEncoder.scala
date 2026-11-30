package ecc.rs

import chisel3._
import chisel3.util._

/** Reed-Solomon encoder with a ready/valid interface.
  *
  * A word of k data symbols goes in, a code word of n symbols comes out one cycle
  * later: the 2t parity symbols first, then the data symbols (see [[RsCode]]). The
  * parity is a linear function of the data, so every parity symbol is an XOR of
  * constant multiples of the data symbols.
  */
class RsEncoder(val code: RsCode) extends Module {
  import code._
  override def desiredName = s"RsEncoder_${n}_$k"

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(Vec(k, UInt(m.W))))
    val out = Decoupled(Vec(n, UInt(m.W)))
  })

  private val parityBits = Seq.tabulate(parity) { j =>
    GfHardware.sum(gf, Seq.tabulate(k)(i => GfHardware.constMul(gf, parityMatrix(i)(j), io.in.bits(i))))
  }

  private val full = RegInit(false.B)
  private val word = Reg(Vec(n, UInt(m.W)))

  io.in.ready := !full || io.out.ready
  when(io.in.fire) {
    for (j <- 0 until parity) word(j) := parityBits(j)
    for (i <- 0 until k) word(parity + i) := io.in.bits(i)
    full := true.B
  }.elsewhen(io.out.fire) {
    full := false.B
  }
  io.out.valid := full
  io.out.bits := word
}
