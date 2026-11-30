package ecc.rs

import chisel3._
import chiseltest._
import chiseltest.RawTester

import java.nio.file.{Files, Paths}
import scala.util.Random

/** Demo: a text goes through a noisy channel, with and without Reed-Solomon.
  *
  * The text is cut into symbols of m bits, k symbols per word, and every word is encoded by the hardware
  * RsEncoder. The channel flips a burst of neighbouring bits in every word. A burst of up to (t - 1) * m + 1 bits touches
  * at most t symbols, which the code always corrects. The last word gets a burst of t * m + 1 bits, which always damages
  * more than t symbols, to show the limit. The same bursts are applied to the plain data to show what an unprotected
  * receiver sees. Both the encoder and the decoder are the generated hardware, simulated.
  *
  * {{{
  * sbt "Test/runMain ecc.rs.RsDemo"                                 // RS(15,11), default simulator
  * sbt "Test/runMain ecc.rs.RsDemo --code 8,8 --verilator"          // RS(255,239), fast simulation with Verilator
  * sbt "Test/runMain ecc.rs.RsDemo --code 3,1 Hello, how are you?"  // RS(7,5) and your own text
  * }}}
  *
  * Options (before the text): `--code m,t` (default 4,2), `--verilator` (needs Verilator, see the README),
  * `--vcd` (writes a waveform to test_run_dir), `--words n` (at least n code words, the text is repeated to fill them,
  * default 4), `--seed n`, `--file path` (the data is a file instead of the text).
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
  // ---- the options ----
  var (m, t) = (4, 2)
  var useVerilator = false
  var useVcd = false
  var minWords = 4
  var seed = 7
  var file: Option[String] = None
  var rest = args.toList
  while (rest.nonEmpty && rest.head.startsWith("--")) {
    rest match {
      case "--code" :: v :: tail => val p = v.split(","); m = p(0).toInt; t = p(1).toInt; rest = tail
      case "--verilator" :: tail => useVerilator = true; rest = tail
      case "--vcd" :: tail => useVcd = true; rest = tail
      case "--words" :: v :: tail => minWords = v.toInt; rest = tail
      case "--seed" :: v :: tail => seed = v.toInt; rest = tail
      case "--file" :: v :: tail => file = Some(v); rest = tail
      case other :: _ => sys.error(s"unknown option $other")
      case Nil =>
    }
  }
  val code = RsCode(m, t)
  val defaultMessage = "Bits flip. Error correcting codes find them and put them back, even when several in a row are wrong."
  val message = if (rest.nonEmpty) rest.mkString(" ") else defaultMessage

  // ---- the data: bytes -> symbols of m bits (bits from the high end), padded with zeros to whole words ----
  val original: Array[Byte] = file.map(f => Files.readAllBytes(Paths.get(f))).getOrElse(message.getBytes("UTF-8"))
  def toSymbols(bytes: Seq[Byte]): Seq[Int] = {
    val bits = bytes.flatMap(b => (7 to 0 by -1).map(i => (b >> i) & 1))
    bits.grouped(m).map(g => g.padTo(m, 0).foldLeft(0)((a, b) => (a << 1) | b)).toSeq
  }
  def toBytes(symbols: Seq[Int]): Array[Byte] = {
    val bits = symbols.flatMap(s => (m - 1 to 0 by -1).map(i => (s >> i) & 1))
    bits.grouped(8).filter(_.length == 8).map(g => g.foldLeft(0)((a, b) => (a << 1) | b).toByte).toArray
  }
  // a short text is repeated until it fills at least minWords code words
  val oneCopy = toSymbols(original.toSeq)
  val copies = math.max(1, math.ceil(minWords.toDouble * code.k / math.max(1, oneCopy.length)).toInt)
  val shown: Array[Byte] = Array.fill(copies)(original).flatten
  val symbols = toSymbols(shown.toSeq)
  val padded = symbols ++ Seq.fill((code.k - symbols.length % code.k) % code.k)(0)
  val words = padded.grouped(code.k).toSeq

  def toText(data: Seq[Int]): String =
    new String(toBytes(data).take(shown.length), "ISO-8859-1").map(ch => if (ch >= ' ' && ch <= '~') ch else '?')

  /** Flips `length` neighbouring bits starting at bit `start` of a word of n symbols (bit 0 is the lowest bit of symbol 0). */
  def burst(word: Seq[Int], start: Int, length: Int): Seq[Int] =
    (start until start + length).foldLeft(word) { (w, bit) => w.updated(bit / m, w(bit / m) ^ (1 << (bit % m))) }

  val safeBurst = (t - 1) * m + 1 // always touches at most t symbols
  val longBurst = t * m + 1 // always touches more than t symbols
  val rnd = new Random(seed)
  val bursts = words.indices.map { i =>
    val length = if (i == words.length - 1 && words.length >= 3) longBurst else 1 + rnd.nextInt(safeBurst)
    (rnd.nextInt(code.n * m - length + 1), length)
  }

  var recovered = Seq.empty[Int]
  var received = Seq.empty[Int]
  var report = Seq.empty[String]
  var cycleCounts = Seq.empty[Int]

  val started = System.nanoTime()
  val annotations = (if (useVerilator) Seq(VerilatorBackendAnnotation) else Seq()) ++ (if (useVcd) Seq(WriteVcdAnnotation) else Seq())
  println(s"$code: building the hardware simulation (${if (useVerilator) "Verilator" else "Treadle"}), ${words.length} words ...")
  RawTester.test(new RsPair(code), annotations) { c =>
    println(f"simulation ready after ${(System.nanoTime() - started) / 1e9}%.0f s, running ...")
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
      cycleCounts :+= cycles + 1
      val wrongSymbols = noisy.zip(codeword).count { case (a, b) => a != b }
      report :+= f"word ${w + 1}%3d: burst of $length%3d bit(s) at bit $start%4d, $wrongSymbols symbol(s) wrong -> " +
        (if (outUncorrectable) "UNCORRECTABLE, flagged" else s"corrected $outErrors symbol(s)") +
        (if (outData == data) ", data restored" else ", data NOT restored") + s" (${cycles + 1} cycles)"
    }
  }
  val seconds = (System.nanoTime() - started) / 1e9

  // ---- the result ----
  def clip(s: String) = if (s.length > 300) s.take(300) + s"... (${s.length} characters)" else s
  val bitsFlipped = bursts.map(_._2).sum
  println(f"\nCode: $code. ${words.length} words of $m-bit symbols, $bitsFlipped bits flipped in bursts, ${seconds}%.0f s in total.\n")
  if (copies > 1) println(s"(the text is repeated $copies times to fill ${words.length} words)\n")
  println("Sent:                 " + clip(toText(words.flatten)))
  println("Plain, after channel: " + clip(toText(received)))
  println("With RS, decoded:     " + clip(toText(recovered)))
  println()
  if (report.length <= 24) report.foreach(println)
  else { report.take(10).foreach(println); println("   ..."); report.takeRight(3).foreach(println) }
  val restored = words.indices.count(i => recovered.slice(i * code.k, (i + 1) * code.k) == words(i))
  val longBursts = bursts.count(_._2 > safeBurst)
  println()
  println(s"$restored of ${words.length} words restored. Every burst of up to $safeBurst bit(s) is corrected, it touches at most $t symbols.")
  println(s"The decoder needed ${cycleCounts.min} to ${cycleCounts.max} clock cycles per word (n + 2t + 4 = ${code.n + 2 * code.t + 4} for a word with errors, a clean word or one that is seen to be uncorrectable early is faster).")
  if (longBursts > 0)
    println(s"$longBursts burst(s) of $longBurst bits are longer than that and damage more than $t symbols, more than the code can correct. " +
      "Then the decoder either reports the word as uncorrectable, or, for some patterns, returns a wrong word without a warning. " +
      "No Reed-Solomon decoder can avoid the second case.")
}
