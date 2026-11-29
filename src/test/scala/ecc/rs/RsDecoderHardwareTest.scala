package ecc.rs

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import scala.util.Random

/** Drives the decoder one word at a time. */
object RsDecoderDriver {

  case class Out(data: Seq[Int], errors: Int, uncorrectable: Boolean)

  /** Sends a received word and waits for the result. Returns the result and the number of cycles used. */
  def decode(c: RsDecoder, word: Seq[Int]): (Out, Int) = {
    var cycles = 0
    c.io.out.ready.poke(false.B)
    for (i <- word.indices) c.io.in.bits(i).poke(word(i).U)
    c.io.in.valid.poke(true.B)
    while (!c.io.in.ready.peek().litToBoolean) { c.clock.step(); cycles += 1 }
    c.clock.step()
    cycles += 1
    c.io.in.valid.poke(false.B)
    while (!c.io.out.valid.peek().litToBoolean) {
      c.clock.step(); cycles += 1
      assert(cycles < 5000, "the decoder never finished")
    }
    val out = Out(
      c.io.out.bits.data.map(_.peek().litValue.toInt),
      c.io.out.bits.errors.peek().litValue.toInt,
      c.io.out.bits.uncorrectable.peek().litToBoolean
    )
    c.io.out.ready.poke(true.B)
    c.clock.step()
    c.io.out.ready.poke(false.B)
    (out, cycles)
  }
}

class RsDecoderHardwareTest extends AnyFlatSpec with ChiselScalatestTester {
  import RsDecoderDriver._

  private def corrupt(word: Seq[Int], errors: Map[Int, Int]): Seq[Int] =
    errors.foldLeft(word) { case (w, (pos, e)) => w.updated(pos, w(pos) ^ e) }

  /** The hardware must give exactly what the model gives. */
  private def expectSame(c: RsDecoder, rs: ReedSolomonModel, received: Seq[Int], label: String): Out = {
    val (hw, _) = decode(c, received)
    val sw = rs.decode(received)
    assert(hw.uncorrectable == sw.uncorrectable, s"$label: uncorrectable flag, received=$received hw=$hw sw=$sw")
    assert(hw.data == sw.data, s"$label: data, received=$received hw=$hw sw=$sw")
    assert(hw.errors == sw.errors, s"$label: error count, received=$received hw=$hw sw=$sw")
    hw
  }

  "RsDecoder" should "pass a clean code word through" in {
    val code = RsCode(4, 2)
    val rs = new ReedSolomonModel(4, 2)
    test(new RsDecoder(code)) { c =>
      val rnd = new Random(1)
      for (_ <- 0 until 20) {
        val data = Seq.fill(code.k)(rnd.nextInt(16))
        val out = expectSame(c, rs, rs.encode(data), "clean")
        assert(out.data == data && out.errors == 0 && !out.uncorrectable)
      }
    }
  }

  it should "correct every single-symbol error in RS(15,11)" in {
    val code = RsCode(4, 2)
    val rs = new ReedSolomonModel(4, 2)
    test(new RsDecoder(code)) { c =>
      val rnd = new Random(2)
      for (_ <- 0 until 3) {
        val data = Seq.fill(code.k)(rnd.nextInt(16))
        val cw = rs.encode(data)
        for (pos <- 0 until code.n; e <- 1 until 16) {
          val out = expectSame(c, rs, corrupt(cw, Map(pos -> e)), "single")
          assert(out.data == data && out.errors == 1 && !out.uncorrectable, s"pos=$pos e=$e")
        }
      }
    }
  }

  it should "correct every pair of wrong symbols in RS(15,11), for every pair of positions, with random values" in {
    val code = RsCode(4, 2)
    val rs = new ReedSolomonModel(4, 2)
    test(new RsDecoder(code)) { c =>
      val rnd = new Random(3)
      for (rep <- 0 until 3; p1 <- 0 until code.n; p2 <- p1 + 1 until code.n) {
        val data = Seq.fill(code.k)(rnd.nextInt(16))
        val errors = Map(p1 -> (1 + rnd.nextInt(15)), p2 -> (1 + rnd.nextInt(15)))
        val out = expectSame(c, rs, corrupt(rs.encode(data), errors), "double")
        assert(out.data == data && out.errors == 2 && !out.uncorrectable, s"errors=$errors")
      }
    }
  }

  it should "correct every error pattern of up to two symbols in RS(7,3)" in {
    val code = RsCode(3, 2)
    val rs = new ReedSolomonModel(3, 2)
    test(new RsDecoder(code)) { c =>
      val rnd = new Random(4)
      for (_ <- 0 until 4) {
        val data = Seq.fill(code.k)(rnd.nextInt(8))
        val cw = rs.encode(data)
        for (p <- 0 until code.n; e <- 1 until 8) expectSame(c, rs, corrupt(cw, Map(p -> e)), "single")
        for (p1 <- 0 until code.n; p2 <- p1 + 1 until code.n; e1 <- 1 until 8; e2 <- 1 until 8) {
          val out = expectSame(c, rs, corrupt(cw, Map(p1 -> e1, p2 -> e2)), "double")
          assert(out.data == data && out.errors == 2)
        }
      }
    }
  }

  it should "correct a burst of bit errors across two adjacent symbols" in {
    val code = RsCode(4, 2)
    val rs = new ReedSolomonModel(4, 2)
    test(new RsDecoder(code)) { c =>
      val rnd = new Random(5)
      for (_ <- 0 until 100) {
        val data = Seq.fill(code.k)(rnd.nextInt(16))
        val start = rnd.nextInt(code.n - 1)
        val errors = Map(start -> (1 + rnd.nextInt(15)), start + 1 -> (1 + rnd.nextInt(15)))
        val out = expectSame(c, rs, corrupt(rs.encode(data), errors), "burst")
        assert(out.data == data && !out.uncorrectable)
      }
    }
  }

  it should "do the same as the model with more errors than it can correct, flagged or not" in {
    val code = RsCode(4, 2)
    val rs = new ReedSolomonModel(4, 2)
    test(new RsDecoder(code)) { c =>
      val rnd = new Random(6)
      var flagged = 0
      for (_ <- 0 until 400) {
        val data = Seq.fill(code.k)(rnd.nextInt(16))
        val count = 3 + rnd.nextInt(3)
        val positions = rnd.shuffle((0 until code.n).toList).take(count)
        val errors = positions.map(p => p -> (1 + rnd.nextInt(15))).toMap
        val out = expectSame(c, rs, corrupt(rs.encode(data), errors), "beyond t")
        if (out.uncorrectable) flagged += 1
      }
      assert(flagged > 0, "some patterns must be noticed")
    }
  }

  it should "match the model on random words, also not close to any code word" in {
    val code = RsCode(4, 2)
    val rs = new ReedSolomonModel(4, 2)
    test(new RsDecoder(code)) { c =>
      val rnd = new Random(7)
      for (_ <- 0 until 300) expectSame(c, rs, Seq.fill(code.n)(rnd.nextInt(16)), "random word")
    }
  }

  it should "work for other codes: more symbols, other first roots" in {
    for ((m, t, b) <- Seq((4, 3, 1), (4, 1, 1), (4, 3, 0), (5, 3, 1), (5, 2, 2), (3, 1, 1))) {
      val code = RsCode(m, t, b)
      val rs = new ReedSolomonModel(m, t, b)
      test(new RsDecoder(code)) { c =>
        val rnd = new Random(m * 10 + t)
        for (_ <- 0 until 60) {
          val data = Seq.fill(code.k)(rnd.nextInt(code.gf.size))
          val count = rnd.nextInt(t + 1)
          val positions = rnd.shuffle((0 until code.n).toList).take(count)
          val errors = positions.map(p => p -> (1 + rnd.nextInt(code.gf.size - 1))).toMap
          val out = expectSame(c, rs, corrupt(rs.encode(data), errors), s"RS($m,$t,$b)")
          assert(out.data == data && out.errors == count && !out.uncorrectable, s"RS($m,$t,$b) errors=$errors")
        }
        // and with too many errors
        for (_ <- 0 until 30) {
          val positions = rnd.shuffle((0 until code.n).toList).take(math.min(code.n, t + 1 + rnd.nextInt(2)))
          val errors = positions.map(p => p -> (1 + rnd.nextInt(code.gf.size - 1))).toMap
          expectSame(c, rs, corrupt(rs.encode(Seq.fill(code.k)(rnd.nextInt(code.gf.size))), errors), s"RS($m,$t,$b) beyond t")
        }
      }
    }
  }

  it should "decode RS(31,25) with up to 3 wrong symbols, including all errors at the ends of the word" in {
    val code = RsCode(5, 3)
    val rs = new ReedSolomonModel(5, 3)
    test(new RsDecoder(code)) { c =>
      val rnd = new Random(8)
      val ends = Seq(Seq(0, 1, 2), Seq(28, 29, 30), Seq(0, 30), Seq(15))
      for (positions <- ends ++ Seq.fill(20)(rnd.shuffle((0 until code.n).toList).take(rnd.nextInt(4)))) {
        val data = Seq.fill(code.k)(rnd.nextInt(32))
        val errors = positions.map(p => p -> (1 + rnd.nextInt(31))).toMap
        val out = expectSame(c, rs, corrupt(rs.encode(data), errors), s"RS(31,25) $errors")
        assert(out.data == data && out.errors == positions.length && !out.uncorrectable)
      }
    }
  }

  it should "take n + 2t + about 4 cycles for a word with errors" in {
    val code = RsCode(4, 2)
    val rs = new ReedSolomonModel(4, 2)
    test(new RsDecoder(code)) { c =>
      val data = Seq.tabulate(code.k)(i => (i + 3) % 16)
      val (_, cycles) = decode(c, corrupt(rs.encode(data), Map(2 -> 5, 9 -> 1)))
      assert(cycles >= code.n && cycles <= code.n + 2 * code.t + 8, s"cycles=$cycles")
    }
  }

  it should "accept a new word after the result has been taken, and hold the result while not ready" in {
    val code = RsCode(4, 2)
    val rs = new ReedSolomonModel(4, 2)
    test(new RsDecoder(code)) { c =>
      val data = Seq.tabulate(code.k)(i => (i * 2 + 1) % 16)
      val cw = corrupt(rs.encode(data), Map(4 -> 3))
      c.io.out.ready.poke(false.B)
      for (i <- cw.indices) c.io.in.bits(i).poke(cw(i).U)
      c.io.in.valid.poke(true.B)
      c.clock.step()
      c.io.in.valid.poke(false.B)
      while (!c.io.out.valid.peek().litToBoolean) c.clock.step()
      // stalled: not ready for 10 cycles, the result must stay and no new word is accepted
      for (_ <- 0 until 10) {
        c.clock.step()
        c.io.out.valid.expect(true.B)
        c.io.in.ready.expect(false.B)
        for (i <- data.indices) c.io.out.bits.data(i).expect(data(i).U)
      }
      c.io.out.ready.poke(true.B)
      c.clock.step()
      c.io.in.ready.expect(true.B)
    }
  }

  it should "generate Verilog for RS(15,11)" in {
    val verilog = _root_.circt.stage.ChiselStage.emitSystemVerilog(new RsDecoder(RsCode(4, 2)))
    assert(verilog.contains("module RsDecoder_15_11"))
  }

  it should "generate Verilog for RS(255,239), too large to simulate here but fine to build" in {
    val verilog = _root_.circt.stage.ChiselStage.emitSystemVerilog(new RsDecoder(RsCode(8, 8)))
    assert(verilog.contains("module RsDecoder_255_239"))
  }
}
