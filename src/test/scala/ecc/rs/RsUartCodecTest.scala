package ecc.rs

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import scala.util.Random

/** The Reed-Solomon codec behind a UART, driven bit by bit by a simulated computer ([[SerialHost]]) and compared with the model.
  *
  * A simulation of the whole codec, bit by bit on the serial line, is slow in the default simulator (about 100 clock cycles per second),
  * so there are few words, and the test of RS(31,25) needs Verilator (see [[VerilatorSupport]]); the others use it when it is installed. The checks that need the same code share one simulation: RS(7,5) for the protocol, RS(15,11) for decoding,
  * RS(31,25) for a burst through a damaged channel. The decoder itself is tested with thousands of words in its own tests.
  */
class RsUartCodecTest extends AnyFlatSpec with ChiselScalatestTester {
  private val E = 0x45
  private val D = 0x44
  private val I = 0x49
  private val cpb = 4 // clock cycles per bit, a real link at 100 MHz and 115200 baud has 868

  private def withHost(code: RsCode)(body: SerialHost => Unit): Unit =
    test(new RsUartCodec(code, cpb)).withAnnotations(VerilatorSupport.annotations) { c =>
      val host = new SerialHost(c.clock, c.io.rx, c.io.tx, cpb)
      host.step(5)
      body(host)
    }

  private def encode(host: SerialHost, data: Seq[Int], n: Int): Seq[Int] = { host.send(E +: data); host.receive(n) }
  private def decode(host: SerialHost, word: Seq[Int], k: Int): (Int, Seq[Int]) = { host.send(D +: word); val r = host.receive(1 + k); (r.head, r.tail) }
  private def damage(word: Seq[Int], errors: Map[Int, Int]) = errors.foldLeft(word) { case (w, (p, v)) => w.updated(p, w(p) ^ v) }

  "RsUartCodec for RS(7,5)" should "answer the commands: info, encode like the model, '?' for the rest, low m bits only, at the speed of the line" in {
    val code = RsCode(3, 1)
    val rs = new ReedSolomonModel(3, 1)
    val rnd = new Random(1)
    withHost(code) { host =>
      // I: which code is it
      host.send(Seq(I))
      assert(host.receive(4) == Seq(3, 1, code.n, code.k), "m, t, n and k")

      // E: the code word comes back, parity first
      for (data <- Seq(Seq.fill(code.k)(0), Seq.fill(code.k)(7)) ++ Seq.fill(4)(Seq.fill(code.k)(rnd.nextInt(8))))
        assert(encode(host, data, code.n) == rs.encode(data), s"data $data")

      // anything else: '?', and it goes on working
      host.send(Seq(0x58)); assert(host.receive(1) == Seq(0x3f))
      host.send(Seq(0x00)); assert(host.receive(1) == Seq(0x3f))
      val data = Seq(1, 6, 3, 0, 5)
      assert(encode(host, data, code.n) == rs.encode(data))

      // only the low m bits of a byte count
      assert(encode(host, data.map(_ | 0xa8), code.n) == rs.encode(data), "the upper bits are ignored")

      // the time is the time of the serial line: 10 bit times for every byte of the command and of the answer
      val before = host.elapsed
      encode(host, data, code.n)
      val used = host.elapsed - before
      val bytes = 1 + code.k + code.n
      assert(used >= bytes * 10 * cpb && used < bytes * 10 * cpb + 40 * cpb, s"$used cycles for $bytes bytes")
    }
  }

  "RsUartCodec for RS(15,11)" should "decode like the model: wrong symbols fixed with their number in the status byte, bit 7 for uncorrectable" in {
    val code = RsCode(4, 2)
    val rs = new ReedSolomonModel(4, 2)
    val rnd = new Random(2)
    withHost(code) { host =>
      for (count <- Seq(0, 2, 1)) {
        val data = Seq.fill(code.k)(rnd.nextInt(16))
        val errors = rnd.shuffle((0 until code.n).toList).take(count).map(p => p -> (1 + rnd.nextInt(15))).toMap
        val (status, out) = decode(host, damage(rs.encode(data), errors), code.k)
        assert(status == count && out == data, s"$count wrong symbols: status $status")
      }
      // more wrong symbols than the code can fix: the same as the model, flagged or not
      var flagged = 0
      for (_ <- 0 until 8) {
        val data = Seq.fill(code.k)(rnd.nextInt(16))
        val errors = rnd.shuffle((0 until code.n).toList).take(3 + rnd.nextInt(3)).map(p => p -> (1 + rnd.nextInt(15))).toMap
        val word = damage(rs.encode(data), errors)
        val sw = rs.decode(word)
        val (status, out) = decode(host, word, code.k)
        assert(status == (if (sw.uncorrectable) 0x80 else sw.errors) && out == sw.data, s"errors $errors")
        if ((status & 0x80) != 0) flagged += 1
      }
      assert(flagged > 0, "some words must be noticed")
    }
  }

  "RsUartCodec for RS(31,25)" should "take words through a damaged channel: encode, damage a burst of t symbols, decode (needs Verilator)" in {
    assume(VerilatorSupport.installed, "Verilator is not installed, the serial link of RS(31,25) is too slow to simulate without it")
    val code = RsCode(5, 3)
    val rnd = new Random(4)
    withHost(code) { host =>
      for (_ <- 0 until 3) {
        val data = Seq.fill(code.k)(rnd.nextInt(32))
        val sent = encode(host, data, code.n)
        val start = rnd.nextInt(code.n - code.t)
        val received = sent.zipWithIndex.map { case (s, i) => if (i >= start && i < start + code.t) s ^ (1 + rnd.nextInt(31)) else s }
        val (status, out) = decode(host, received, code.k)
        assert(status == code.t && out == data, s"burst of ${code.t} symbols at $start")
      }
    }
  }

  "RsUartCodec" should "generate Verilog" in {
    val verilog = _root_.circt.stage.ChiselStage.emitSystemVerilog(new RsUartCodec(RsCode(4, 2), 868))
    assert(verilog.contains("module RsUartCodec_15_11"))
  }
}
