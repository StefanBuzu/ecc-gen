package ecc.rs

import chisel3._
import chiseltest._
import chiseltest.RawTester

import scala.util.Random

/** Demo: a text goes through a noisy channel, with and without Reed-Solomon.
  *
  * Run it with `sbt "Test/runMain ecc.rs.RsDemo"`. The text is cut into 4-bit symbols, 11 symbols
  * per word, and every word is encoded by the hardware RsEncoder (RS(15,11)). The channel flips a
  * burst of neighbouring bits in every word. A burst of up to 5 bits touches at most 2 symbols, which the
  * code corrects. The last word gets a longer burst, beyond what the code can correct, to show the limit. The same bursts
  * are applied to the plain text to show what an unprotected receiver sees.
  * Both the encoder and the decoder are the generated hardware, simulated.
  */
/** The encoder and the decoder in one module, because a chiseltest simulation cannot be nested in another one. */
class RsPair(val code: RsCode) extends Module {
  private val e = Module(new RsEncoder(code))
  private val d = Module(new RsDecoder(code))
  val enc = IO(chiselTypeOf(e.io))
  val dec = IO(chiselTypeOf(d.io))
  enc <> e.io
  dec <> d.io
}

object RsDemo extends App {
  val code = RsCode(4, 2)
  val message = if (args.nonEmpty) args.mkString(" ") else "Bits flip. Error correcting codes find them and put them back, even when several in a row are wrong."
  val seed = 7

  // text -> 4-bit symbols (two per byte), padded with zeros to whole words
  val nibbles = message.getBytes("UTF-8").toSeq.flatMap(b => Seq((b >> 4) & 0xF, b & 0xF))
  val padded = nibbles ++ Seq.fill((code.k - nibbles.length % code.k) % code.k)(0)
  val words = padded.grouped(code.k).toSeq

  def toText(symbols: Seq[Int]): String = {
    val bytes = symbols.grouped(2).collect { case Seq(hi, lo) => ((hi << 4) | lo).toByte }.toArray
    new String(bytes, "UTF-8").map(ch => if (ch >= ' ' && ch <= '~') ch else '?')
  }

  /** Flips `length` neighbouring bits starting at bit `start` of a word of n symbols (bit 0 is the lowest bit of symbol 0). */
  def burst(word: Seq[Int], start: Int, length: Int): Seq[Int] =
    (start until start + length).foldLeft(word) { (w, bit) => w.updated(bit / code.m, w(bit / code.m) ^ (1 << (bit % code.m))) }

  val rnd = new Random(seed)
  val bursts = words.indices.map { i =>
    // the last word gets a burst that is too long for the code (9 bits can touch 3 symbols)
    val length = if (i == words.length - 1 && words.length > 3) 9 else 1 + rnd.nextInt(5)
    (rnd.nextInt(code.n * code.m - length + 1), length)
  }

  var recovered = Seq.empty[Int]
  var received = Seq.empty[Int]
  var report = Seq.empty[String]

  RawTester.test(new RsPair(code)) { c =>
    for ((data, (w, (start, length))) <- words.zip(words.indices.zip(bursts))) {
      // encode with the hardware
      c.enc.out.ready.poke(true.B)
      c.enc.in.valid.poke(true.B)
      data.indices.foreach(i => c.enc.in.bits(i).poke(data(i).U))
      c.clock.step()
      c.enc.in.valid.poke(false.B)
      val codeword = c.enc.out.bits.map(_.peek().litValue.toInt)
      c.clock.step()

      // the channel
      val noisy = burst(codeword, start, length)
      received ++= noisy.drop(code.parity)

      // decode with the hardware
      var cycles = 0
      c.dec.out.ready.poke(false.B)
      noisy.indices.foreach(i => c.dec.in.bits(i).poke(noisy(i).U))
      c.dec.in.valid.poke(true.B)
      c.clock.step()
      c.dec.in.valid.poke(false.B)
      while (!c.dec.out.valid.peek().litToBoolean) { c.clock.step(); cycles += 1 }
      val outData = c.dec.out.bits.data.map(_.peek().litValue.toInt)
      val outErrors = c.dec.out.bits.errors.peek().litValue.toInt
      val outUncorrectable = c.dec.out.bits.uncorrectable.peek().litToBoolean
      c.dec.out.ready.poke(true.B)
      c.clock.step()
      c.dec.out.ready.poke(false.B)

      recovered ++= outData
      val wrongSymbols = noisy.zip(codeword).count { case (a, b) => a != b }
      report :+= f"word ${w + 1}%2d: burst of $length%d bit(s) at bit $start%2d, $wrongSymbols symbol(s) wrong -> " +
        (if (outUncorrectable) "UNCORRECTABLE, flagged" else s"corrected $outErrors symbol(s)") +
        (if (outData == data) ", data restored" else ", data NOT restored")
    }
  }

  val bitsFlipped = bursts.map(_._2).sum
  println(s"Code: $code. ${words.length} words, $bitsFlipped bits flipped in bursts.\n")
  println("Sent:                " + message)
  println("Plain, after channel: " + toText(received.take(nibbles.length)))
  println("With RS, decoded:     " + toText(recovered.take(nibbles.length)))
  println()
  report.foreach(println)
  val restored = words.indices.count(i => recovered.slice(i * code.k, (i + 1) * code.k) == words(i))
  val longBursts = bursts.count(_._2 > 5)
  println()
  println(s"$restored of ${words.length} words restored. Every burst of up to 5 bits is corrected, it touches at most 2 symbols.")
  if (longBursts > 0)
    println(s"$longBursts burst(s) are longer than that and can touch 3 symbols, more than the code can correct. Then the decoder " +
      "either reports the word as uncorrectable, or, for some patterns, returns a wrong word without a warning. " +
      "No Reed-Solomon decoder can avoid the second case.")
}
