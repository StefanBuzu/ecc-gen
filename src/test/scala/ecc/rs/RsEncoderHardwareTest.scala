package ecc.rs

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import scala.util.Random

class RsEncoderHardwareTest extends AnyFlatSpec with ChiselScalatestTester {

  /** Sends data words through the encoder with the given stall patterns and returns the code words. */
  private def run(c: RsEncoder, words: Seq[Seq[Int]], rnd: Random, inRate: Double, outRate: Double): Seq[Seq[Int]] = {
    var sent = 0
    var got = Seq.empty[Seq[Int]]
    var cycles = 0
    while (got.length < words.length && cycles < 100000) {
      val offer = sent < words.length && rnd.nextDouble() < inRate
      c.io.in.valid.poke(offer.B)
      if (sent < words.length) for (i <- words(sent).indices) c.io.in.bits(i).poke(words(sent)(i).U)
      val take = rnd.nextDouble() < outRate
      c.io.out.ready.poke(take.B)
      val accepted = offer && c.io.in.ready.peek().litToBoolean
      if (take && c.io.out.valid.peek().litToBoolean) got :+= c.io.out.bits.map(_.peek().litValue.toInt)
      c.clock.step()
      if (accepted) sent += 1
      cycles += 1
    }
    c.io.in.valid.poke(false.B)
    got
  }

  private def check(code: RsCode, count: Int, inRate: Double, outRate: Double): Unit = {
    val rs = new ReedSolomonModel(code.m, code.t, code.firstRoot)
    val rnd = new Random(code.m * 100 + code.t)
    val words = Seq.fill(count)(Seq.fill(code.k)(rnd.nextInt(code.gf.size)))
    test(new RsEncoder(code)) { c =>
      val out = run(c, words, rnd, inRate, outRate)
      assert(out.length == words.length, "all words must come out")
      for ((w, o) <- words.zip(out)) {
        assert(o == rs.encode(w), s"$code: wrong code word for $w")
        assert(rs.isCodeword(o), s"$code: not a code word")
      }
    }
  }

  "RsEncoder" should "match the reference model for RS(15,11)" in check(RsCode(4, 2), 300, 1.0, 1.0)
  it should "match the reference model for RS(7,3)" in check(RsCode(3, 2), 300, 1.0, 1.0)
  it should "match the reference model for RS(15,9) with t = 3" in check(RsCode(4, 3), 200, 1.0, 1.0)
  it should "match the reference model for RS(31,25) with t = 3 and first root 0" in check(RsCode(5, 3, 0), 100, 1.0, 1.0)
  it should "match the reference model for RS(63,55) with t = 4" in check(RsCode(6, 4), 50, 1.0, 1.0)
  it should "return every word once and in order under random stalls" in {
    check(RsCode(4, 2), 200, 0.5, 1.0)
    check(RsCode(4, 2), 200, 1.0, 0.5)
    check(RsCode(4, 2), 200, 0.5, 0.5)
    check(RsCode(4, 2), 200, 0.9, 0.1)
  }

  it should "generate Verilog for RS(15,11)" in {
    val verilog = _root_.circt.stage.ChiselStage.emitSystemVerilog(new RsEncoder(RsCode(4, 2)))
    assert(verilog.contains("module RsEncoder_15_11"))
  }

  it should "generate Verilog for RS(255,239), too large to simulate here but fine to build" in {
    val verilog = _root_.circt.stage.ChiselStage.emitSystemVerilog(new RsEncoder(RsCode(8, 8)))
    assert(verilog.contains("module RsEncoder_255_239"))
  }
}
