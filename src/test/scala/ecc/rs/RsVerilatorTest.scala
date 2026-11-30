package ecc.rs

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import scala.sys.process._
import scala.util.{Random, Try}

/** The Reed-Solomon hardware against the model, simulated with Verilator.
  *
  * Verilator compiles the generated Verilog to C++ and runs it natively, much faster than the default simulator
  * (Treadle). This is what makes RS(255,239) possible to simulate, the other tests stop at RS(31,25). The tests
  * are skipped (cancelled) when Verilator is not installed. ChiselTest works with Verilator up to version 5.48.
  */
class RsVerilatorTest extends AnyFlatSpec with ChiselScalatestTester {
  import RsDecoderDriver._

  private lazy val verilatorInstalled: Boolean = Try(Seq("verilator", "--version").!!(ProcessLogger(_ => ()))).isSuccess

  private def needVerilator(): Unit = assume(verilatorInstalled, "Verilator is not installed, the test is skipped")

  private def corrupt(word: Seq[Int], errors: Map[Int, Int]): Seq[Int] =
    errors.foldLeft(word) { case (w, (pos, e)) => w.updated(pos, w(pos) ^ e) }

  /** Flips `length` neighbouring bits starting at bit `start` of a word (bit 0 is the lowest bit of symbol 0). */
  private def burst(word: Seq[Int], m: Int, start: Int, length: Int): Seq[Int] =
    (start until start + length).foldLeft(word) { (w, bit) => w.updated(bit / m, w(bit / m) ^ (1 << (bit % m))) }

  /** The hardware must give exactly what the model gives. */
  private def expectSame(c: RsDecoder, rs: ReedSolomonModel, received: Seq[Int], label: String): Out = {
    val (hw, _) = decode(c, received)
    val sw = rs.decode(received)
    assert(hw.uncorrectable == sw.uncorrectable, s"$label: uncorrectable flag, hw=${hw.uncorrectable} sw=${sw.uncorrectable}")
    assert(hw.data == sw.data, s"$label: data")
    assert(hw.errors == sw.errors, s"$label: error count, hw=${hw.errors} sw=${sw.errors}")
    hw
  }

  "Verilator" should "simulate the RS(7,5) decoder like the model" in {
    needVerilator()
    val code = RsCode(3, 1)
    val rs = new ReedSolomonModel(3, 1)
    test(new RsDecoder(code)).withAnnotations(Seq(VerilatorBackendAnnotation)) { c =>
      val rnd = new Random(1)
      for (_ <- 0 until 40) {
        val data = Seq.fill(code.k)(rnd.nextInt(8))
        val count = rnd.nextInt(3) // 0, 1 and 2 wrong symbols, 2 is more than the code can fix
        val errors = rnd.shuffle((0 until code.n).toList).take(count).map(p => p -> (1 + rnd.nextInt(7))).toMap
        val out = expectSame(c, rs, corrupt(rs.encode(data), errors), s"RS(7,5) errors=$errors")
        if (count <= 1) assert(out.data == data && out.errors == count && !out.uncorrectable)
      }
    }
  }

  it should "simulate the RS(255,239) encoder like the model" in {
    needVerilator()
    val code = RsCode(8, 8)
    val rs = new ReedSolomonModel(8, 8)
    test(new RsEncoder(code)).withAnnotations(Seq(VerilatorBackendAnnotation)) { c =>
      val rnd = new Random(2)
      c.io.out.ready.poke(true.B)
      for (_ <- 0 until 5) {
        val data = Seq.fill(code.k)(rnd.nextInt(256))
        for (i <- data.indices) c.io.in.bits(i).poke(data(i).U)
        c.io.in.valid.poke(true.B)
        c.clock.step()
        c.io.in.valid.poke(false.B)
        c.io.out.valid.expect(true.B)
        val word = c.io.out.bits.map(_.peek().litValue.toInt)
        assert(word == rs.encode(data), "wrong code word")
        assert(rs.isCodeword(word))
        c.clock.step()
      }
    }
  }

  it should "simulate the RS(255,239) decoder like the model, with 0 to 8 wrong symbols, a burst and too many" in {
    needVerilator()
    val code = RsCode(8, 8)
    val rs = new ReedSolomonModel(8, 8)
    test(new RsDecoder(code)).withAnnotations(Seq(VerilatorBackendAnnotation)) { c =>
      val rnd = new Random(3)
      def randomErrors(count: Int) = rnd.shuffle((0 until code.n).toList).take(count).map(p => p -> (1 + rnd.nextInt(255))).toMap

      // 0 to 8 wrong symbols, everything must be corrected. Errors at both ends of the word, too
      for (count <- 0 to 8) {
        val data = Seq.fill(code.k)(rnd.nextInt(256))
        val errors = if (count == 8) randomErrors(6) ++ Map(0 -> 0x5A, 254 -> 0xA5) else randomErrors(count)
        val out = expectSame(c, rs, corrupt(rs.encode(data), errors), s"RS(255,239) $count errors")
        assert(out.data == data && out.errors == errors.size && !out.uncorrectable, s"$count wrong symbols must be corrected")
      }

      // the worst burst that is still guaranteed: 57 bits in a row touch at most 8 bytes, 1 + 7 * 8 bits
      for (start <- Seq(7, 8, 1000)) {
        val data = Seq.fill(code.k)(rnd.nextInt(256))
        val out = expectSame(c, rs, burst(rs.encode(data), 8, start, 57), s"RS(255,239) burst at bit $start")
        assert(out.data == data && !out.uncorrectable, "a burst of 57 bits must be corrected")
      }

      // more wrong symbols than the code can fix: the hardware must do what the model does, flagged or not
      for (count <- Seq(9, 10, 16, 40)) {
        val data = Seq.fill(code.k)(rnd.nextInt(256))
        expectSame(c, rs, corrupt(rs.encode(data), randomErrors(count)), s"RS(255,239) $count errors")
      }
    }
  }
}
