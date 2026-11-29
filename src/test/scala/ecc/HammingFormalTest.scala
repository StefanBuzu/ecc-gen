package ecc

import chisel3._
import chisel3.util._
import chiseltest._
import chiseltest.formal._
import org.scalatest.flatspec.AnyFlatSpec

/** Encoder, one flipped bit, decoder. The data and the position of the flip are free inputs for the solver. */
class SingleFlipProperty(width: Int, secded: Boolean) extends Module {
  val code = HammingCode(width, secded)
  val io = IO(new Bundle {
    val data = Input(UInt(width.W))
    val flip = Input(UInt(log2Ceil(code.codeWidth + 1).W)) // 0: no flip, i: flip bit i-1
  })
  val enc = Module(new HammingEncoder(code))
  enc.io.data := io.data
  val mask = VecInit((0 until code.codeWidth).map(i => io.flip === (i + 1).U)).asUInt
  val dec = Module(new HammingDecoder(code))
  dec.io.codeword := enc.io.codeword ^ mask
  assume(io.flip <= code.codeWidth.U)

  assert(dec.io.data === io.data, "a single flipped bit must be corrected")
  assert(!dec.io.uncorrectable, "a single flipped bit must not be reported as uncorrectable")
}

/** Encoder, two flipped bits, decoder: SECDED must report them. */
class DoubleFlipProperty(width: Int) extends Module {
  val code = HammingCode(width, secded = true)
  val io = IO(new Bundle {
    val data = Input(UInt(width.W))
    val first = Input(UInt(log2Ceil(code.codeWidth).W))
    val second = Input(UInt(log2Ceil(code.codeWidth).W))
  })
  val enc = Module(new HammingEncoder(code))
  enc.io.data := io.data
  val mask = VecInit((0 until code.codeWidth).map(i => io.first === i.U || io.second === i.U)).asUInt
  val dec = Module(new HammingDecoder(code))
  dec.io.codeword := enc.io.codeword ^ mask
  assume(io.first < code.codeWidth.U && io.second < code.codeWidth.U)
  assume(io.first =/= io.second)

  assert(dec.io.uncorrectable, "two flipped bits must be reported as uncorrectable")
}

/** Formal verification: the solver checks all data words and all flip positions, not only some of them. */
class HammingFormalTest extends AnyFlatSpec with ChiselScalatestTester with Formal {

  "Hamming SEC" should "correct every single flipped bit, for every data word" taggedAs ecc.FormalTag in {
    for (width <- Seq(4, 8, 11, 16, 32, 64))
      verify(new SingleFlipProperty(width, secded = false), Seq(BoundedCheck(1), Z3EngineAnnotation))
  }

  "Hamming SECDED" should "correct every single flipped bit, for every data word" taggedAs ecc.FormalTag in {
    for (width <- Seq(4, 8, 11, 16, 32, 64))
      verify(new SingleFlipProperty(width, secded = true), Seq(BoundedCheck(1), Z3EngineAnnotation))
  }

  it should "report every pair of flipped bits as uncorrectable, for every data word" taggedAs ecc.FormalTag in {
    for (width <- Seq(4, 8, 11, 16, 32, 64))
      verify(new DoubleFlipProperty(width), Seq(BoundedCheck(1), Z3EngineAnnotation))
  }
}
