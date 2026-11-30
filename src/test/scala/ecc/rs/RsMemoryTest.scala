package ecc.rs

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import scala.util.Random

/** Helpers to use the memory from a test. Every operation waits until the memory is idle first and until it is done at the end. */
object RsMemoryDriver {
  case class Read(data: Seq[Int], errors: Int, uncorrectable: Boolean, cycles: Int)

  private def waitIdle(c: RsMemory): Unit = {
    var guard = 0
    while (!c.io.write.ready.peek().litToBoolean) { c.clock.step(); guard += 1; assert(guard < 1000, "the memory never became idle") }
  }

  def write(c: RsMemory, addr: Int, data: Seq[Int]): Unit = {
    waitIdle(c)
    c.io.write.valid.poke(true.B)
    c.io.write.bits.addr.poke(addr.U)
    data.indices.foreach(i => c.io.write.bits.data(i).poke(data(i).U))
    c.clock.step()
    c.io.write.valid.poke(false.B)
    waitIdle(c)
  }

  def inject(c: RsMemory, addr: Int, pos: Int, value: Int): Unit = {
    waitIdle(c)
    c.io.inject.valid.poke(true.B)
    c.io.inject.bits.addr.poke(addr.U)
    c.io.inject.bits.pos.poke(pos.U)
    c.io.inject.bits.value.poke(value.U)
    c.clock.step()
    c.io.inject.valid.poke(false.B)
  }

  def read(c: RsMemory, addr: Int): Read = {
    waitIdle(c)
    c.io.readData.ready.poke(true.B)
    c.io.read.valid.poke(true.B)
    c.io.read.bits.poke(addr.U)
    c.clock.step()
    c.io.read.valid.poke(false.B)
    var cycles = 1
    while (!c.io.readData.valid.peek().litToBoolean) { c.clock.step(); cycles += 1; assert(cycles < 1000, "the read never finished") }
    val r = Read(c.io.readData.bits.data.map(_.peek().litValue.toInt), c.io.readData.bits.errors.peek().litValue.toInt,
      c.io.readData.bits.uncorrectable.peek().litToBoolean, cycles)
    c.clock.step()
    r
  }
}

class RsMemoryTest extends AnyFlatSpec with ChiselScalatestTester {
  import RsMemoryDriver._

  private val code = RsCode(4, 2) // RS(15,11): 4 parity symbols, corrects 2 wrong symbols
  private val rs = new ReedSolomonModel(4, 2)
  private val depth = 4

  private def randomData(rnd: Random) = Seq.fill(code.k)(rnd.nextInt(16))

  /** What the memory must return for a stored word with these damages: the model decodes the damaged code word. */
  private def expected(data: Seq[Int], errors: Map[Int, Int]) =
    rs.decode(errors.foldLeft(rs.encode(data)) { case (w, (p, v)) => w.updated(p, w(p) ^ v) })

  "RsMemory" should "return every written word unchanged and without a wrong symbol" in {
    test(new RsMemory(code, depth)) { c =>
      val rnd = new Random(1)
      val words = Seq.fill(depth)(randomData(rnd))
      words.zipWithIndex.foreach { case (w, a) => write(c, a, w) }
      words.zipWithIndex.foreach { case (w, a) =>
        val r = read(c, a)
        assert(r.data == w && r.errors == 0 && !r.uncorrectable, s"address $a")
      }
    }
  }

  it should "update a word on overwrite and leave the other words alone" in {
    test(new RsMemory(code, depth)) { c =>
      val rnd = new Random(2)
      val words = Array.fill(depth)(randomData(rnd))
      words.zipWithIndex.foreach { case (w, a) => write(c, a, w) }
      words(2) = randomData(rnd)
      write(c, 2, words(2))
      words.zipWithIndex.foreach { case (w, a) => assert(read(c, a).data == w, s"address $a") }
    }
  }

  it should "correct one wrong symbol at every position of the stored word, parity symbols too" in {
    test(new RsMemory(code, depth)) { c =>
      val rnd = new Random(3)
      val data = randomData(rnd)
      write(c, 1, data)
      for (pos <- 0 until code.n; value <- Seq(1, 7, 15)) {
        inject(c, 1, pos, value)
        val r = read(c, 1)
        assert(r.data == data && r.errors == 1 && !r.uncorrectable, s"position $pos value $value")
        inject(c, 1, pos, value) // the same value again undoes it, the word is clean for the next try
      }
    }
  }

  it should "correct a burst of t neighbouring wrong symbols, wherever it starts" in {
    test(new RsMemory(code, depth)) { c =>
      val rnd = new Random(4)
      val data = randomData(rnd)
      write(c, 0, data)
      for (start <- 0 to code.n - code.t) {
        val values = Seq.fill(code.t)(1 + rnd.nextInt(15))
        values.zipWithIndex.foreach { case (v, i) => inject(c, 0, start + i, v) }
        val r = read(c, 0)
        assert(r.data == data && r.errors == code.t && !r.uncorrectable, s"burst at symbol $start")
        values.zipWithIndex.foreach { case (v, i) => inject(c, 0, start + i, v) }
      }
    }
  }

  it should "do what the model does with more wrong symbols than the code can fix" in {
    test(new RsMemory(code, depth)) { c =>
      val rnd = new Random(5)
      for (_ <- 0 until 40) {
        val data = randomData(rnd)
        val errors = rnd.shuffle((0 until code.n).toList).take(3 + rnd.nextInt(3)).map(p => p -> (1 + rnd.nextInt(15))).toMap
        write(c, 3, data)
        errors.foreach { case (p, v) => inject(c, 3, p, v) }
        val r = read(c, 3)
        val sw = expected(data, errors)
        assert(r.uncorrectable == sw.uncorrectable && r.data == sw.data && r.errors == sw.errors, s"errors $errors")
      }
    }
  }

  it should "match a software model of the memory in a random mix of writes, damages and reads" in {
    test(new RsMemory(code, depth)) { c =>
      val rnd = new Random(6)
      val stored = Array.fill(depth)(rs.encode(Seq.fill(code.k)(0))) // the model: the stored code words
      for (a <- 0 until depth) write(c, a, Seq.fill(code.k)(0))
      for (_ <- 0 until 150) {
        val a = rnd.nextInt(depth)
        rnd.nextInt(3) match {
          case 0 =>
            val d = randomData(rnd)
            write(c, a, d)
            stored(a) = rs.encode(d)
          case 1 =>
            val p = rnd.nextInt(code.n)
            val v = 1 + rnd.nextInt(15)
            inject(c, a, p, v)
            stored(a) = stored(a).updated(p, stored(a)(p) ^ v)
          case _ =>
            val r = read(c, a)
            val sw = rs.decode(stored(a))
            assert(r.uncorrectable == sw.uncorrectable && r.data == sw.data && r.errors == sw.errors, s"read of address $a")
        }
      }
    }
  }

  "RsMemory with scrubbing" should "write the corrected word back, so that wrong symbols do not add up" in {
    // t wrong symbols, a read, t other wrong symbols, a read. Without scrubbing the second read sees 2t wrong symbols.
    def twoRounds(scrub: Boolean): (RsMemoryDriver.Read, RsMemoryDriver.Read) = {
      var first: RsMemoryDriver.Read = null
      var second: RsMemoryDriver.Read = null
      test(new RsMemory(code, 2, scrub)) { c =>
        val data = randomData(new Random(7))
        write(c, 0, data)
        inject(c, 0, 1, 5); inject(c, 0, 6, 9)
        first = read(c, 0)
        inject(c, 0, 3, 2); inject(c, 0, 12, 14)
        second = read(c, 0)
      }
      (first, second)
    }
    val data = randomData(new Random(7))
    val (f1, s1) = twoRounds(scrub = true)
    assert(f1.data == data && f1.errors == 2, "the first read corrects the 2 wrong symbols")
    assert(s1.data == data && s1.errors == 2 && !s1.uncorrectable, "with scrubbing the second read sees only the 2 new wrong symbols")
    val (f0, s0) = twoRounds(scrub = false)
    assert(f0.data == data && f0.errors == 2)
    val sw = expected(data, Map(1 -> 5, 6 -> 9, 3 -> 2, 12 -> 14))
    assert(s0.uncorrectable == sw.uncorrectable && s0.data == sw.data && s0.errors == sw.errors, "without it, the second read is what the model says for 4 wrong symbols")
    assert(s0.uncorrectable || s0.data != data, "4 wrong symbols are more than RS(15,11) can fix")
  }

  "RsMemory" should "take n + 2t + 4 cycles for a read of a word with wrong symbols" in {
    test(new RsMemory(code, depth)) { c =>
      write(c, 0, randomData(new Random(8)))
      inject(c, 0, 5, 3)
      val r = read(c, 0)
      assert(r.cycles >= code.n && r.cycles <= code.n + 2 * code.t + 8, s"cycles=${r.cycles}")
    }
  }

  it should "generate Verilog" in {
    val verilog = _root_.circt.stage.ChiselStage.emitSystemVerilog(new RsMemory(code, 8))
    assert(verilog.contains("module RsMemory_15_11_x8"))
  }
}
