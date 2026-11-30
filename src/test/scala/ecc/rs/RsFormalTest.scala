package ecc.rs

import chisel3._
import chisel3.util._
import chiseltest._
import chiseltest.formal._
import org.scalatest.flatspec.AnyFlatSpec

/** One field axiom of the multiplier, for every operand.
  *
  * Every axiom is its own proof, so that an easy one is not held up by a hard one. Proving that two
  * multipliers are equal is hard for a SAT solver, associativity of the 8-bit field is the slowest.
  */
class GfAxiom(m: Int, axiom: String) extends Module {
  override def desiredName = s"GfAxiom_${m}_$axiom" // the name shows up in the proof logs
  val gf = new GaloisField(m)
  val io = IO(new Bundle {
    val a = Input(UInt(m.W))
    val b = Input(UInt(m.W))
    val c = Input(UInt(m.W))
  })
  private def mul(x: UInt, y: UInt) = GfHardware.mul(gf, x, y)

  axiom match {
    case "commutative" => assert(mul(io.a, io.b) === mul(io.b, io.a))
    case "associative" => assert(mul(mul(io.a, io.b), io.c) === mul(io.a, mul(io.b, io.c)))
    case "distributive" => assert(mul(io.a, io.b ^ io.c) === (mul(io.a, io.b) ^ mul(io.a, io.c)))
    case "identity" =>
      assert(mul(io.a, 1.U(m.W)) === io.a)
      assert(mul(io.a, 0.U(m.W)) === 0.U)
    case "inverse" =>
      when(io.a =/= 0.U) { assert(mul(io.a, GfHardware.inv(gf, io.a)) === 1.U) }
    case "constants" =>
      // a multiplier by a constant must agree with the general multiplier, for every constant
      for (constant <- 0 until gf.size)
        assert(GfHardware.constMul(gf, constant, io.a) === mul(constant.U(m.W), io.a), s"constant $constant")
  }
}

/** The encoder output is a code word: all syndromes are zero, for every data word. */
class EncoderOutputIsCodeword(code: RsCode) extends Module {
  override def desiredName = s"EncoderOutputIsCodeword_${code.n}_${code.k}"
  import code._
  val io = IO(new Bundle {
    val data = Input(Vec(k, UInt(m.W)))
  })
  val enc = Module(new RsEncoder(code))
  enc.io.in.valid := true.B
  enc.io.in.bits := io.data
  enc.io.out.ready := true.B
  val syndromes = Seq.tabulate(parity) { j =>
    GfHardware.sum(gf, Seq.tabulate(n)(i => GfHardware.constMul(gf, gf.alphaPow((firstRoot + j) * i), enc.io.out.bits(i))))
  }
  when(enc.io.out.valid) {
    for (s <- syndromes) assert(s === 0.U, "every syndrome of an encoded word is zero")
  }
}

/** Any data word, any `errorCount` wrong symbols at any positions with any non-zero error values: the decoder fixes them. */
class DecoderCorrectsErrors(code: RsCode, errorCount: Int) extends Module {
  override def desiredName = s"DecoderCorrectsErrors_${code.n}_${code.k}_$errorCount"
  import code._
  val io = IO(new Bundle {
    val data = Input(Vec(k, UInt(m.W)))
    val pos = Input(Vec(errorCount, UInt(log2Ceil(n).W)))
    val value = Input(Vec(errorCount, UInt(m.W)))
  })
  for (e <- 0 until errorCount) {
    assume(io.pos(e) < n.U)
    assume(io.value(e) =/= 0.U)
    for (f <- e + 1 until errorCount) assume(io.pos(e) =/= io.pos(f))
  }

  // the code word, as the encoder builds it, with the errors added
  private val parityWords = Seq.tabulate(parity) { j =>
    GfHardware.sum(gf, Seq.tabulate(k)(i => GfHardware.constMul(gf, parityMatrix(i)(j), io.data(i))))
  }
  private val codeword = parityWords ++ io.data
  private val received = VecInit(Seq.tabulate(n) { i =>
    codeword(i) ^ GfHardware.sum(gf, Seq.tabulate(errorCount)(e => Mux(io.pos(e) === i.U, io.value(e), 0.U(m.W))))
  })

  val dec = Module(new RsDecoder(code))
  private val started = RegInit(false.B)
  started := true.B
  dec.io.in.valid := !started
  dec.io.in.bits := received
  dec.io.out.ready := true.B
  private val sent = RegEnable(io.data, !started)

  private val latency = n + 2 * t + 4 // cycle in which the result is valid
  private val cycles = RegInit(0.U(8.W))
  when(cycles =/= 255.U) { cycles := cycles + 1.U }
  private val sawResult = RegInit(false.B)

  when(dec.io.out.valid) {
    sawResult := true.B
    assert(dec.io.out.bits.data === sent, "the decoder returns the data that was sent")
    assert(!dec.io.out.bits.uncorrectable, "up to t wrong symbols are never reported as uncorrectable")
    assert(dec.io.out.bits.errors === errorCount.U, "the number of corrected symbols is right")
  }
  // not vacuous: the decoder really has produced its result by then
  when(cycles === (latency + 2).U) {
    assert(sawResult, "the decoder finished")
  }
}

/** Formal verification with Z3: all data words, all error positions and values at once. */
class RsFormalTest extends AnyFlatSpec with ChiselScalatestTester with Formal {

  private val easy = Seq("identity", "commutative", "distributive", "inverse", "constants")

  "GF multiplier" should "satisfy every field axiom for every operand, in GF(2^3), GF(2^4) and GF(2^5)" taggedAs ecc.FormalTag in {
    for (m <- Seq(3, 4, 5); axiom <- easy :+ "associative")
      verify(new GfAxiom(m, axiom), Seq(BoundedCheck(1), Z3EngineAnnotation))
  }

  it should "be commutative and distributive, have a correct inverse and correct constant multipliers in GF(2^8)" taggedAs ecc.FormalTag in {
    for (axiom <- easy) verify(new GfAxiom(8, axiom), Seq(BoundedCheck(1), Z3EngineAnnotation))
  }

  it should "be associative in GF(2^8)" taggedAs ecc.FormalTag in {
    verify(new GfAxiom(8, "associative"), Seq(BoundedCheck(1), Z3EngineAnnotation))
  }

  "RsEncoder" should "output only code words, for every data word" taggedAs ecc.FormalTag in {
    // Z3 finds XOR-heavy parity hard: the larger codes did not finish in over an hour, so only the small ones are proved
    for (code <- Seq(RsCode(3, 1), RsCode(3, 2)))
      verify(new EncoderOutputIsCodeword(code), Seq(BoundedCheck(3), Z3EngineAnnotation))
  }

  "RsDecoder" should "correct every single wrong symbol in RS(7,5), for every word, position and value" taggedAs ecc.FormalTag in {
    val code = RsCode(3, 1)
    verify(new DecoderCorrectsErrors(code, 1), Seq(BoundedCheck(code.n + 2 * code.t + 8), Z3EngineAnnotation))
  }

  it should "correct every single wrong symbol in RS(7,3), for every word, position and value" taggedAs ecc.FormalTag in {
    val code = RsCode(3, 2)
    verify(new DecoderCorrectsErrors(code, 1), Seq(BoundedCheck(code.n + 2 * code.t + 8), Z3EngineAnnotation))
  }

  it should "correct every pair of wrong symbols in RS(7,3), for every word, positions and values" taggedAs ecc.FormalTag in {
    val code = RsCode(3, 2)
    verify(new DecoderCorrectsErrors(code, 2), Seq(BoundedCheck(code.n + 2 * code.t + 8), Z3EngineAnnotation))
  }
}
