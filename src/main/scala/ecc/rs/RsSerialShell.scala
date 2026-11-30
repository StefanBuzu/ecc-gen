package ecc.rs

import chisel3._
import chisel3.util._

/** Wraps the Reed-Solomon encoder so that it needs only a few pins: the word goes in one bit at a time and the code word comes
  * out one bit at a time. Used to measure the maximum clock frequency (Fmax) of the encoder: the chip has no pins for a whole
  * word at once (RS(31,25) has more ports than the iCE40 has pins), and the path through the encoder is the same.
  *
  *  - `shiftIn`: shift the bit `din` into the input register (k symbols), the first bit ends up as the highest,
  *  - `start`: encode the input register,
  *  - `done`: the code word is in the output register,
  *  - `shiftOut`: shift the output register by one bit, `dout` is its lowest bit.
  */
class RsEncoderShell(val code: RsCode) extends Module {
  import code._
  override def desiredName = s"RsEncoderShell_${n}_$k"

  val io = IO(new Bundle {
    val din = Input(Bool())
    val shiftIn = Input(Bool())
    val start = Input(Bool())
    val shiftOut = Input(Bool())
    val dout = Output(Bool())
    val done = Output(Bool())
  })

  private val enc = Module(new RsEncoder(code))
  private val inReg = RegInit(0.U((k * m).W))
  private val outReg = RegInit(0.U((n * m).W))
  private val finished = RegInit(false.B)

  when(io.shiftIn) { inReg := Cat(inReg(k * m - 2, 0), io.din) }

  enc.io.in.valid := io.start
  enc.io.in.bits := inReg.asTypeOf(Vec(k, UInt(m.W)))
  enc.io.out.ready := true.B
  when(enc.io.out.fire) {
    outReg := enc.io.out.bits.asUInt
    finished := true.B
  }.elsewhen(io.shiftOut) {
    outReg := outReg >> 1
  }
  when(io.start) { finished := false.B }

  io.dout := outReg(0)
  io.done := finished
}

/** The same for the decoder: the received word goes in one bit at a time (n symbols), the result comes out one bit at a time:
  * the k data symbols, then the number of corrected symbols and the uncorrectable flag.
  */
class RsDecoderShell(val code: RsCode) extends Module {
  import code._
  override def desiredName = s"RsDecoderShell_${n}_$k"

  val io = IO(new Bundle {
    val din = Input(Bool())
    val shiftIn = Input(Bool())
    val start = Input(Bool())
    val shiftOut = Input(Bool())
    val dout = Output(Bool())
    val done = Output(Bool())
  })

  private val dec = Module(new RsDecoder(code))
  private val resultWidth = k * m + log2Ceil(t + 1) + 1
  private val inReg = RegInit(0.U((n * m).W))
  private val outReg = RegInit(0.U(resultWidth.W))
  private val finished = RegInit(false.B)

  when(io.shiftIn) { inReg := Cat(inReg(n * m - 2, 0), io.din) }

  dec.io.in.valid := io.start
  dec.io.in.bits := inReg.asTypeOf(Vec(n, UInt(m.W)))
  dec.io.out.ready := true.B
  when(dec.io.out.fire) {
    outReg := Cat(dec.io.out.bits.uncorrectable, dec.io.out.bits.errors, dec.io.out.bits.data.asUInt)
    finished := true.B
  }.elsewhen(io.shiftOut) {
    outReg := outReg >> 1
  }
  when(io.start) { finished := false.B }

  io.dout := outReg(0)
  io.done := finished
}

/** Generate the Verilog of the shells for every code size and of the UART codec for the small ones, for the Fmax measurement
  * (scripts/synth_fmax.py): `sbt "runMain ecc.rs.RsShellGen"`. The files are written to `generated/synth_fmax`.
  * The UART codec has 104 clock cycles per bit, 115200 baud with the 12 MHz clock of the MAX1000 board.
  */
object RsShellGen extends App {
  val dir = Array("--target-dir", "generated/synth_fmax")
  for ((m, t) <- Seq((3, 1), (4, 2), (5, 3), (6, 4), (8, 8))) {
    val code = RsCode(m, t)
    println(code)
    _root_.circt.stage.ChiselStage.emitSystemVerilogFile(new RsEncoderShell(code), dir, RsVerilog.yosysFriendly)
    _root_.circt.stage.ChiselStage.emitSystemVerilogFile(new RsDecoderShell(code), dir, RsVerilog.yosysFriendly)
  }
  for ((m, t) <- Seq((3, 1), (4, 2), (5, 3)))
    _root_.circt.stage.ChiselStage.emitSystemVerilogFile(new RsUartCodec(RsCode(m, t), 104), dir, RsVerilog.yosysFriendly)
}
