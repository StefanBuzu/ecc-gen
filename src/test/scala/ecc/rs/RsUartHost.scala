package ecc.rs

import chisel3._
import chiseltest._
import chiseltest.RawTester

import java.nio.file.{Files, Paths}
import scala.util.Random

/** The computer side of the Reed-Solomon UART link: a text or a file goes to the hardware over a serial line, is damaged on the
  * way, and comes back repaired. The hardware is the generated [[RsUartCodec]], simulated bit by bit, the line has the timing of a
  * real UART.
  *
  * The program does what a program on a computer would do with a board on a serial port:
  *  1. asks the hardware which code it is (command `I`) and checks that it is the code it expects,
  *  2. cuts the data into words of k symbols (bytes are packed into symbols of m bits), the last word is shorter,
  *  3. for every word: `E` and the data, the hardware sends the code word back; only the parity and the data that is used are kept
  *     (a shortened word), a burst of neighbouring bits in it is flipped, `D` and the word, the hardware sends the data back,
  *  4. writes down what it got and counts the bytes and the time.
  *
  * {{{
  * sbt "Test/runMain ecc.rs.RsUartHost"                                  // RS(15,11), the default text
  * sbt "Test/runMain ecc.rs.RsUartHost --code 8,8 --verilator Hello"     // RS(255,239), Verilator, your text
  * sbt "Test/runMain ecc.rs.RsUartHost --file in.bin --out out.bin"      // a file, the repaired file is written to out.bin
  * }}}
  *
  * Options (before the text): `--code m,t` (default 4,2), `--cpb n` (clock cycles per bit, default 4, a real link at 100 MHz and
  * 115200 baud has 868), `--verilator`, `--file path`, `--out path`, `--seed n`, `--damage n` (wrong bits per word, default: a burst
  * that the code always corrects, in the last word one that is too long).
  */
object RsUartHost extends App {
  var (m, t) = (4, 2)
  var cpb = 4
  var useVerilator = false
  var file: Option[String] = None
  var out: Option[String] = None
  var seed = 7
  var damageBits: Option[Int] = None
  var rest = args.toList
  while (rest.nonEmpty && rest.head.startsWith("--")) {
    rest match {
      case "--code" :: v :: tail => val p = v.split(","); m = p(0).toInt; t = p(1).toInt; rest = tail
      case "--cpb" :: v :: tail => cpb = v.toInt; rest = tail
      case "--verilator" :: tail => useVerilator = true; rest = tail
      case "--file" :: v :: tail => file = Some(v); rest = tail
      case "--out" :: v :: tail => out = Some(v); rest = tail
      case "--seed" :: v :: tail => seed = v.toInt; rest = tail
      case "--damage" :: v :: tail => damageBits = Some(v.toInt); rest = tail
      case other :: _ => sys.error(s"unknown option $other")
      case Nil =>
    }
  }
  val code = RsCode(m, t)
  import code.{k, n}
  val parity = 2 * t
  val message = if (rest.nonEmpty) rest.mkString(" ") else "Agile hardware design: a text goes over a serial line to a Reed-Solomon codec, is damaged on the way and comes back."
  val original: Array[Byte] = file.map(f => Files.readAllBytes(Paths.get(f))).getOrElse(message.getBytes("UTF-8"))

  // ---- bytes <-> symbols of m bits, bits from the high end, the last symbol is padded with zero bits ----
  def toSymbols(bytes: Seq[Byte]): Seq[Int] = {
    val bits = bytes.flatMap(b => (7 to 0 by -1).map(i => (b >> i) & 1))
    bits.grouped(m).map(g => g.padTo(m, 0).foldLeft(0)((a, b) => (a << 1) | b)).toSeq
  }
  def toBytes(symbols: Seq[Int]): Array[Byte] = {
    val bits = symbols.flatMap(s => (m - 1 to 0 by -1).map(i => (s >> i) & 1))
    bits.grouped(8).filter(_.length == 8).map(g => g.foldLeft(0)((a, b) => (a << 1) | b).toByte).toArray
  }
  def asText(b: Seq[Byte]): String = b.map { x => val c = x & 0xff; if (c >= 0x20 && c <= 0x7e) c.toChar else '?' }.mkString

  val symbols = toSymbols(original.toSeq)
  val words = symbols.grouped(k).toSeq // the last one can have fewer than k symbols
  val safeBurst = (t - 1) * m + 1 // bits in a row that touch at most t symbols
  val longBurst = t * m + 1 // bits in a row that always touch more than t symbols
  val rnd = new Random(seed)

  /** Flips `length` neighbouring bits of a word, starting at bit `start` (bit 0 is the lowest bit of symbol 0). */
  def burst(word: Seq[Int], start: Int, length: Int): Seq[Int] =
    (start until start + length).foldLeft(word) { (w, bit) => w.updated(bit / m, w(bit / m) ^ (1 << (bit % m))) }

  val command = Map("E" -> 0x45, "D" -> 0x44, "I" -> 0x49)
  var report = Seq.empty[String]
  var recovered = Seq.empty[Int]
  var damagedData = Seq.empty[Int]
  var bytesOnLine = 0L
  var cycles = 0L
  var totalBitsFlipped = 0

  val started = System.nanoTime()
  val annotations = if (useVerilator) Seq(VerilatorBackendAnnotation) else Seq()
  println(s"$code behind a UART (${cpb} clock cycles per bit), ${original.length} bytes = ${words.length} words. " +
    s"Building the hardware simulation (${if (useVerilator) "Verilator" else "Treadle"}) ...")
  RawTester.test(new RsUartCodec(code, cpb), annotations) { c =>
    val host = new SerialHost(c.clock, c.io.rx, c.io.tx, cpb)
    host.step(5)
    def send(bytes: Seq[Int]): Unit = { host.send(bytes); bytesOnLine += bytes.length }
    def receive(count: Int): Seq[Int] = { bytesOnLine += count; host.receive(count) }

    // 1. which code is behind the line
    send(Seq(command("I")))
    val info = receive(4)
    println(s"the hardware says: m = ${info(0)}, t = ${info(1)}, n = ${info(2)}, k = ${info(3)}")
    require(info == Seq(m, t, n, k), s"that is not $code")

    // 2 and 3. the words
    for ((data, w) <- words.zipWithIndex) {
      val d = data.length
      val padded = data ++ Seq.fill(k - d)(0)
      send(command("E") +: padded)
      val codeword = receive(n)
      val sent = codeword.take(parity + d) // only the parity and the data that is used travel, the zeros are not sent
      val length = damageBits.getOrElse(if (w == words.length - 1 && words.length >= 3) longBurst else 1 + rnd.nextInt(safeBurst))
      val start = rnd.nextInt(sent.length * m - length + 1)
      val received = burst(sent, start, math.min(length, sent.length * m))
      totalBitsFlipped += length
      send(command("D") +: (received ++ Seq.fill(n - received.length)(0)))
      val reply = receive(1 + k)
      val status = reply.head
      val decoded = reply.tail.take(d)
      val inPadding = reply.tail.drop(d).exists(_ != 0) // a change in the part that is never sent cannot be real
      val uncorrectable = (status & 0x80) != 0 || inPadding
      val result = if (uncorrectable) received.drop(parity) else decoded
      recovered ++= result
      damagedData ++= received.drop(parity)
      val wrong = received.zip(sent).count { case (a, b) => a != b }
      report :+= f"word ${w + 1}%3d: $d%3d data symbols, burst of $length%3d bit(s), $wrong symbol(s) wrong -> " +
        (if (uncorrectable) "UNCORRECTABLE, flagged" else s"corrected ${status & 0x7f} symbol(s)") +
        (if (result == data) ", data restored" else ", data NOT restored")
    }
    cycles = host.elapsed
  }
  val seconds = (System.nanoTime() - started) / 1e9

  val restoredBytes = toBytes(recovered).take(original.length)
  val damagedBytes = toBytes(damagedData).take(original.length)
  println(s"\nsimulation of $code over a serial line took ${seconds.toInt} s\n")
  if (original.length <= 400 && file.isEmpty) {
    println("Sent:                 " + asText(original.toSeq))
    println("Plain, after channel: " + asText(damagedBytes.toSeq))
    println("With RS, restored:    " + asText(restoredBytes.toSeq))
    println()
  }
  if (report.length <= 24) report.foreach(println)
  else { report.take(10).foreach(println); println("   ..."); report.takeRight(3).foreach(println) }
  val restoredWords = words.indices.count(i => recovered.slice(words.take(i).map(_.length).sum, words.take(i + 1).map(_.length).sum) == words(i))
  println(s"\n$restoredWords of ${words.length} words restored, ${if (restoredBytes.sameElements(original)) "all bytes are the same as sent" else s"${restoredBytes.zip(original).count { case (a, b) => a != b }} bytes differ from what was sent"}.")
  println(s"$totalBitsFlipped bits were flipped in bursts, a burst of up to $safeBurst bit(s) is always corrected.")
  val bitTimeUs = 1e6 / 115200
  println(f"On the line: $bytesOnLine bytes, ${bytesOnLine * 10} bits. At 115200 baud that is ${bytesOnLine * 10 * bitTimeUs / 1000}%.0f ms, the hardware itself needs " +
    f"${(words.length * (n + 2 * t + 4)) / 100e6 * 1000}%.3f ms of that at 100 MHz (n + 2t + 4 = ${n + 2 * t + 4} cycles per word). The line is the limit.")
  out.foreach { path => Files.write(Paths.get(path), restoredBytes); println(s"the restored data is written to $path") }
}
