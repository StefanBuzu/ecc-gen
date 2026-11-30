package ecc.rs

import chisel3._
import chisel3.util._

/** A write request: `data` has the k data symbols of the code. */
class RsMemoryWrite(code: RsCode, addrWidth: Int) extends Bundle {
  val addr = UInt(addrWidth.W)
  val data = Vec(code.k, UInt(code.m.W))
}

/** Damages one stored symbol, like a particle or a failing cell would: `value` is XORed into symbol `pos` of the stored code word. */
class RsMemoryInject(code: RsCode, addrWidth: Int) extends Bundle {
  val addr = UInt(addrWidth.W)
  val pos = UInt(log2Ceil(code.n).max(1).W) // 0 to 2t - 1 are the parity symbols, then the data symbols
  val value = UInt(code.m.W)
}

/** A memory that stores every word as a Reed-Solomon code word, so that wrong symbols are found and fixed when the word is read.
  *
  * Like the Hamming [[ecc.EccMemory]], but for symbols: a burst of flipped bits damages only a few symbols, and up to t wrong
  * symbols of a stored word are corrected, whatever the bits inside them. The decoder needs n + 2t + 4 clock cycles, so the memory
  * has a ready/valid interface and does one operation at a time:
  *
  *  - `write`: the data symbols go through the encoder, the whole code word is stored,
  *  - `read`: the stored code word goes through the decoder, `readData` has the corrected data, the number of corrected symbols and
  *    `uncorrectable` (see [[RsDecoded]]),
  *  - `inject`: damages a stored symbol, to test and to show what the code does. It is only accepted when the memory is idle.
  *
  * With `scrub` a word that had wrong symbols is encoded again and written back after it has been read, so wrong symbols do not
  * add up over time (this is what real ECC memories do).
  *
  * @param code  the Reed-Solomon code
  * @param depth number of words
  * @param scrub write the corrected word back after a read that found wrong symbols
  */
class RsMemory(val code: RsCode, val depth: Int, val scrub: Boolean = false) extends Module {
  import code._
  require(depth > 0, "depth must be at least 1")
  override def desiredName = s"RsMemory_${n}_${k}_x$depth${if (scrub) "_scrub" else ""}"

  val addrWidth = log2Ceil(depth).max(1)

  val io = IO(new Bundle {
    val write = Flipped(Decoupled(new RsMemoryWrite(code, addrWidth)))
    val read = Flipped(Decoupled(UInt(addrWidth.W)))
    val readData = Decoupled(new RsDecoded(code))
    val inject = Flipped(Decoupled(new RsMemoryInject(code, addrWidth)))
  })

  // every stored word is a complete code word of n symbols
  private val mem = Mem(depth, Vec(n, UInt(m.W)))
  private val enc = Module(new RsEncoder(code))
  private val dec = Module(new RsDecoder(code))

  private object S extends ChiselEnum { val idle, writing, reading = Value }
  private val state = RegInit(S.idle)
  private val addr = Reg(UInt(addrWidth.W)) // the address of the operation that is running

  private val idle = state === S.idle
  io.write.ready := idle
  io.read.ready := idle && !io.write.valid
  io.inject.ready := idle && !io.write.valid && !io.read.valid

  // after a read that found and fixed wrong symbols, the corrected word is encoded again and written back
  private val scrubNow = scrub.B && dec.io.out.fire && dec.io.out.bits.errors =/= 0.U && !dec.io.out.bits.uncorrectable

  // the encoder takes the data of a write request, or the corrected data of a read
  enc.io.in.valid := io.write.fire || scrubNow
  enc.io.in.bits := Mux(scrubNow, dec.io.out.bits.data, io.write.bits.data)
  enc.io.out.ready := state === S.writing

  // the decoder takes the stored word of a read request
  dec.io.in.valid := io.read.fire
  dec.io.in.bits := mem.read(io.read.bits)
  dec.io.out.ready := io.readData.ready && state === S.reading
  io.readData.valid := dec.io.out.valid && state === S.reading
  io.readData.bits := dec.io.out.bits

  when(io.write.fire) { addr := io.write.bits.addr; state := S.writing }
  when(io.read.fire) { addr := io.read.bits; state := S.reading }
  when(state === S.writing && enc.io.out.valid) { state := S.idle }
  when(state === S.reading && dec.io.out.fire) { state := Mux(scrubNow, S.writing, S.idle) }

  // one write port: the code word of the encoder, or a damaged symbol
  private val current = mem.read(io.inject.bits.addr)
  when(state === S.writing && enc.io.out.valid) {
    mem.write(addr, enc.io.out.bits)
  }.elsewhen(io.inject.fire) {
    mem.write(io.inject.bits.addr, VecInit(current.zipWithIndex.map { case (x, i) => Mux(io.inject.bits.pos === i.U, x ^ io.inject.bits.value, x) }))
  }
}

/** Generate Verilog for a Reed-Solomon memory, e.g. `sbt "runMain ecc.rs.RsMemoryGen 4 2 16"` for RS(15,11) and 16 words.
  * The arguments are m, t, the depth and optionally `scrub`. The file is written to `generated/rs`.
  */
object RsMemoryGen extends App {
  val m = if (args.length > 0) args(0).toInt else 4
  val t = if (args.length > 1) args(1).toInt else 2
  val depth = if (args.length > 2) args(2).toInt else 16
  val scrub = args.contains("scrub")
  val code = RsCode(m, t)
  println(s"$code, $depth words${if (scrub) ", with scrubbing" else ""}")
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(new RsMemory(code, depth, scrub), Array("--target-dir", "generated/rs"), RsVerilog.yosysFriendly)
}
