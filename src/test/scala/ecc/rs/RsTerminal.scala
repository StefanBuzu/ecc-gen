package ecc.rs

import chisel3._
import chiseltest._
import chiseltest.RawTester

import scala.io.StdIn
import scala.util.Random

/** Reed-Solomon encoder and decoder hardware in a terminal session: type text, bytes or symbols in, see what the simulated hardware gives.
  *
  * One simulation of the generated RsEncoder and RsDecoder stays open and you type commands:
  * {{{
  * encode text agile hardware design   a text (UTF-8 bytes), shortened: only the parity and the text are sent
  * encode bytes 61 67 69 6c 65         bytes in hex, shortened the same way
  * encode example                      all k data symbols of an example (also: encode example2, encode random, or k symbols in hex)
  * flip 4:05 10:1f                     changes symbols of the last sent word: position:value, the value is XORed in (flip random 2: 2 random symbols)
  * decode                              decodes the changed word (or the last sent word). Also: decode 11 18 11 05 ...
  * help, quit
  * }}}
  *
  * The hardware is not changed for short messages. A message of d data symbols is padded with zeros to the k symbols of the code
  * for the encoder, and only the 2t parity symbols and the d data symbols are sent (a shortened code). For the decoder the zeros
  * are put back. If the decoder claims to have corrected a symbol in the part that is never sent, the word is reported as
  * uncorrectable, because that cannot be a real error.
  *
  * It is started with scripts/rs_terminal.sh, for example `scripts/rs_terminal.sh --code 8,8 --verilator`
  * (RS(255,239), simulated with Verilator). Options: `--code m,t` (default 4,2), `--verilator`, `--no-color`,
  * `--cmd "encode text hello"` (run this command first, can be repeated). Without --cmd the commands are read from the keyboard or a pipe.
  */
object RsTerminal extends App {
  // ---- the options ----
  var (m, t) = (4, 2)
  var useVerilator = false
  var color = true
  var commands = Seq.empty[String]
  var rest = args.toList
  while (rest.nonEmpty) {
    rest match {
      case "--code" :: v :: tail => val p = v.split(","); m = p(0).toInt; t = p(1).toInt; rest = tail
      case "--verilator" :: tail => useVerilator = true; rest = tail
      case "--no-color" :: tail => color = false; rest = tail
      case "--cmd" :: v :: tail => commands :+= v; rest = tail
      case other :: _ => sys.error(s"unknown option $other")
      case Nil =>
    }
  }
  val code = RsCode(m, t)
  import code.{k, n}
  val parityCount = 2 * t
  val width = (m + 3) / 4 // hex digits of one symbol, as in the port panel of the browser viewer
  def sym(x: Int): String = s"%0${width}x".format(x)
  def plainWord(w: Seq[Int]): String = w.map(sym).mkString(" ")

  // ---- text colors ----
  private def paint(c: String, s: String) = if (color) s"\u001b[$c" + "m" + s + "\u001b[0m" else s
  def orange(s: String) = paint("1;38;5;208", s)
  def blue(s: String) = paint("1;38;5;75", s)
  def green(s: String) = paint("1;32", s)
  def red(s: String) = paint("1;31", s)
  def label(s: String) = s.padTo(15, ' ')
  /** parity and data of a code word, in two colors (with a bar between them when there are no colors) */
  def split(w: Seq[Int]): String = orange(plainWord(w.take(parityCount))) + (if (color) " " else " | ") + blue(plainWord(w.drop(parityCount)))

  // ---- bytes and text, as symbols of m bits (bits from the high end, the last symbol is padded with zero bits) ----
  def toSymbols(bytes: Seq[Byte]): Seq[Int] = {
    val bits = bytes.flatMap(b => (7 to 0 by -1).map(i => (b >> i) & 1))
    bits.grouped(m).map(g => g.padTo(m, 0).foldLeft(0)((a, b) => (a << 1) | b)).toSeq
  }
  def toBytes(symbols: Seq[Int]): Seq[Byte] = {
    val bits = symbols.flatMap(s => (m - 1 to 0 by -1).map(i => (s >> i) & 1))
    bits.grouped(8).filter(_.length == 8).map(g => g.foldLeft(0)((a, b) => (a << 1) | b).toByte).toSeq
  }
  def hexBytes(b: Seq[Byte]): String = b.map(x => "%02x".format(x & 0xff)).mkString(" ")
  def asText(b: Seq[Byte]): String = b.map { x => val c = x & 0xff; if (c >= 0x20 && c <= 0x7e) c.toChar else '.' }.mkString
  val maxBytes = k * m / 8 // the most bytes that fit into the data symbols of one word
  val exampleText = "agile hardware design".take(maxBytes)

  // ---- the examples, the same as in the browser viewer ----
  val example1 = Seq.tabulate(k)(i => (7 * i + 3) % code.gf.size)
  val example2 = Seq.tabulate(k)(i => (13 * i + i * i + 5) % code.gf.size)
  val rnd = new Random(1)

  /** Reads symbols in hex, between `min` and `max` of them. A message is returned for text that does not fit. */
  def parse(tokens: Seq[String], min: Int, max: Int): Either[String, Seq[Int]] = {
    val parts = if (tokens.length == 1 && width == 1 && tokens.head.length > 1) tokens.head.map(_.toString) else tokens
    val top = code.gf.size - 1
    val bad = parts.filter(p => !p.matches("[0-9a-fA-F]+") || Integer.parseInt(p, 16) > top)
    if (bad.nonEmpty) Left(s"A symbol has $m bits, so only the hex values 0 to ${sym(top)} are allowed. ${bad.take(3).mkString(" ")} cannot be used.")
    else if (min == max && parts.length != min) Left(s"Type exactly $min symbols, you typed ${parts.length}.")
    else if (parts.length < min || parts.length > max) Left(s"Type $min to $max symbols, you typed ${parts.length}.")
    else Right(parts.map(Integer.parseInt(_, 16)))
  }

  /** Reads bytes in hex, with or without spaces. */
  def parseBytes(tokens: Seq[String]): Either[String, Seq[Byte]] = {
    val s = tokens.mkString
    if (s.isEmpty) Left("Type some bytes in hex, for example encode bytes 61 67 69 6c 65")
    else if (!s.matches("[0-9a-fA-F]+") || s.length % 2 != 0) Left("Bytes are two hex digits each, for example 61 67 69. \"" + tokens.mkString(" ") + "\" cannot be used.")
    else Right(s.grouped(2).map(h => Integer.parseInt(h, 16).toByte).toSeq)
  }

  // ---- the session state ----
  var lastData: Option[Seq[Int]] = None // the k data symbols that went into the encoder (zeros added)
  var lastWord: Option[Seq[Int]] = None // the last code word from the encoder, all n symbols
  var lastSent = 0 // how many symbols of it are sent: the parity and the data that is not padding
  var lastBytes: Option[Seq[Byte]] = None // the bytes of the last encode text or encode bytes
  var damaged: Option[Seq[Int]] = None // the last sent word after `flip`

  def sentWord: Option[Seq[Int]] = lastWord.map(_.take(lastSent))

  /** Encodes `dataSymbols` (padded with zeros to k) with the hardware and shows the result. */
  def encodeAndShow(c: RsPair, dataSymbols: Seq[Int], bytes: Option[Seq[Byte]], text: Option[String]): Unit = {
    val d = dataSymbols.length
    if (d == 0) println(red("Nothing to encode."))
    else if (d > k) println(red(s"Too long: at most $maxBytes bytes fit into one word of $code, that is $k data symbols of $m bits."))
    else {
      val padded = dataSymbols ++ Seq.fill(k - d)(0)
      c.enc.out.ready.poke(true.B)
      padded.indices.foreach(i => c.enc.in.bits(i).poke(padded(i).U))
      c.enc.in.valid.poke(true.B)
      c.clock.step()
      c.enc.in.valid.poke(false.B)
      val valid = c.enc.out.valid.peek().litToBoolean
      val word = c.enc.out.bits.map(_.peek().litValue.toInt)
      c.clock.step()
      lastData = Some(padded); lastWord = Some(word); lastSent = parityCount + d; lastBytes = bytes; damaged = None
      text.foreach(s => println(label("text in") + blue(s)))
      bytes.foreach(b => println(label("bytes in") + blue(hexBytes(b))))
      if (bytes.isEmpty || m != 8) println(label("data in") + blue(plainWord(dataSymbols)))
      println(label("code word out") + split(word.take(lastSent)))
      if (d < k)
        println(s"$lastSent symbols are sent: $parityCount parity + $d data. The other ${k - d} data ${if (k - d == 1) "symbol is a zero" else "symbols are zeros"} that ${if (k - d == 1) "is" else "are"} not sent (shortened code RS($lastSent,$d)).")
      println(orange(s"orange = $parityCount parity symbols added") + ", " + blue("blue = the data, unchanged") + s". out_valid = $valid")
    }
  }

  def encodeCommand(c: RsPair, raw: String): Unit = {
    val args = raw.split("[\\s,]+").filter(_.nonEmpty).toSeq
    val TextCmd = """(?s)text(?:\s+(.*))?""".r
    raw match {
      case TextCmd(textOrNull) =>
        val text = Option(textOrNull).map(_.trim).filter(_.nonEmpty).getOrElse(exampleText)
        val bytes = text.getBytes("UTF-8").toSeq
        if (bytes.length > maxBytes) println(red(s"Too long: at most $maxBytes bytes fit into one word of $code, you typed ${bytes.length}."))
        else encodeAndShow(c, toSymbols(bytes), Some(bytes), Some(text))
      case _ => args match {
        case "bytes" +: rest => parseBytes(rest) match {
          case Left(msg) => println(red(msg))
          case Right(b) if b.length > maxBytes => println(red(s"Too long: at most $maxBytes bytes fit into one word of $code, you typed ${b.length}."))
          case Right(b) => encodeAndShow(c, toSymbols(b), Some(b), None)
        }
        case Seq() | Seq("example") => encodeAndShow(c, example1, None, None)
        case Seq("example2") => encodeAndShow(c, example2, None, None)
        case Seq("random") => encodeAndShow(c, Seq.fill(k)(rnd.nextInt(code.gf.size)), None, None)
        case other => parse(other, k, k) match {
          case Left(msg) => println(red(msg))
          case Right(d) => encodeAndShow(c, d, None, None)
        }
      }
    }
  }

  def flipCommand(args: Seq[String]): Unit = {
    val base = sentWord
    def show(w: Seq[Int]): Unit = {
      damaged = Some(w)
      println(label("received word") + split(w))
      val changed = w.indices.count(i => w(i) != base.get(i))
      println(s"$changed symbol(s) changed compared with the sent word. The code corrects up to $t.")
    }
    if (base.isEmpty) println(red("Nothing to change yet, run encode first."))
    else {
      val len = base.get.length
      args match {
        case Seq("random", count) if count.matches("[0-9]+") && count.toInt <= len =>
          val positions = rnd.shuffle((0 until len).toList).take(count.toInt)
          show(positions.foldLeft(base.get)((w, p) => w.updated(p, w(p) ^ (1 + rnd.nextInt(code.gf.size - 1)))))
        case Seq() => println(red(s"Type position:value pairs, for example flip 4:05 10:1f (positions 0 to ${len - 1}, values in hex), or flip random 2."))
        case _ =>
          val pairs = args.map(_.split(":")).map {
            case Array(p, v) if p.matches("[0-9]+") && v.matches("[0-9a-fA-F]+") => Right((p.toInt, Integer.parseInt(v, 16)))
            case _ => Left("not understood")
          }
          val bad = pairs.zip(args).collect { case (Left(_), a) => a }
          val outOfRange = pairs.collect { case Right((p, v)) if p >= len || v > code.gf.size - 1 || v == 0 => s"$p:${sym(v)}" }
          if (bad.nonEmpty) println(red("Not understood: " + bad.mkString(" ") + ". Use position:value, for example 4:05."))
          else if (outOfRange.nonEmpty) println(red(s"Out of range: ${outOfRange.mkString(" ")}. Positions are 0 to ${len - 1} (only the sent symbols), values 1 to ${sym(code.gf.size - 1)} in hex."))
          else show(pairs.collect { case Right(x) => x }.foldLeft(base.get) { case (word, (p, v)) => word.updated(p, word(p) ^ v) })
      }
    }
  }

  def decodeCommand(c: RsPair, args: Seq[String]): Unit = {
    val received: Either[String, Seq[Int]] =
      if (args.nonEmpty) parse(args, parityCount + 1, n)
      else damaged.orElse(sentWord).toRight("Nothing to decode yet, run encode first, or type a word: decode 11 18 ...")
    received match {
      case Left(msg) => println(red(msg))
      case Right(w) =>
        val len = w.length
        val d = len - parityCount // data symbols that are really sent, the others are zeros that are put back here
        val padded = w ++ Seq.fill(n - len)(0)
        var cycles = 0
        c.dec.out.ready.poke(false.B)
        padded.indices.foreach(i => c.dec.in.bits(i).poke(padded(i).U))
        c.dec.in.valid.poke(true.B)
        c.clock.step()
        c.dec.in.valid.poke(false.B)
        while (!c.dec.out.valid.peek().litToBoolean && cycles < n + 4 * t + 100) { c.clock.step(); cycles += 1 }
        val dataAll = c.dec.out.bits.data.map(_.peek().litValue.toInt)
        val errors = c.dec.out.bits.errors.peek().litValue.toInt
        val flagged = c.dec.out.bits.uncorrectable.peek().litToBoolean
        c.dec.out.ready.poke(true.B)
        c.clock.step()
        c.dec.out.ready.poke(false.B)
        // an error in the part that is never sent cannot be real: the decoder was fooled by more than t wrong symbols
        val inPadding = dataAll.drop(d).exists(_ != 0)
        val uncorrectable = flagged || inPadding
        val data = if (inPadding) w.drop(parityCount) else dataAll.take(d)
        println(label("received word") + split(w))
        val what = if (uncorrectable) "received" else "decoded" // an uncorrectable word is returned as it was received
        println(label(s"$what data") + (if (uncorrectable) red(plainWord(data)) else blue(plainWord(data))))
        val sameLength = len == lastSent
        val bytes = toBytes(data)
        if (m == 8 || (sameLength && lastBytes.isDefined)) {
          val shown = if (sameLength && lastBytes.isDefined) bytes.take(lastBytes.get.length) else bytes
          println(label(s"$what bytes") + (if (uncorrectable) red(hexBytes(shown)) else blue(hexBytes(shown))))
          println(label(s"$what text") + (if (uncorrectable) red(asText(shown)) else blue(asText(shown))))
        }
        println(label("result") + (if (inPadding && !flagged) red("UNCORRECTABLE") + ", it would change a symbol that is never sent, so more than " + t + " symbols were wrong; the data is returned as received"
        else if (uncorrectable) red("UNCORRECTABLE") + ", the data is returned as received"
        else if (errors == 0) green("no error found") else green(s"corrected $errors wrong symbol" + (if (errors == 1) "" else "s"))))
        if (sameLength) lastData.foreach { sent =>
          println(label("same as sent?") + (if (data == sent.take(d)) green("yes, the data is restored")
          else red("NO, wrong data" + (if (uncorrectable) "" else " and no warning"))))
        }
        println(label("clock cycles") + s"${cycles + 1} (n + 2t + 4 = ${n + 2 * t + 4} for a word with errors, the hardware always decodes all $n symbols)")
    }
  }

  def help(): Unit = {
    println(
      s"""Commands (symbols are hex, $m bits each, one word = $parityCount parity symbols + $k data symbols = $n, at most $maxBytes bytes of data):
         |  encode text agile hardware design   encode a text, only the parity and the text are sent (shortened code). No text: an example
         |  encode bytes 61 67 69 6c 65         encode bytes in hex
         |  encode example                      encode all $k data symbols of an example (also: encode example2, encode random, or $k symbols: encode 03 0a ...)
         |  flip 4:05 10:1f                     change symbols of the last sent word, position:value (the value is XORed in). flip random 2: 2 random symbols
         |  decode                              decode the changed word, or the last sent word
         |  decode 11 18 ...                    decode a word you type, $parityCount parity symbols and 1 to $k data symbols
         |  help, quit""".stripMargin)
  }

  /** Runs one command line. Returns false for quit. */
  def run(c: RsPair, line: String): Boolean = {
    val trimmed = line.trim
    val words = trimmed.split("[\\s,]+").filter(_.nonEmpty).toSeq
    words match {
      case Seq() => true
      case "quit" +: _ | "exit" +: _ => false
      case "help" +: _ => help(); true
      case "encode" +: _ => encodeCommand(c, trimmed.drop("encode".length).trim); true
      case "flip" +: a => flipCommand(a); true
      case "decode" +: a => decodeCommand(c, a); true
      case other +: _ => println(red(s"Unknown command $other.") + " Type help."); true
    }
  }

  val interactive = System.console() != null && commands.isEmpty
  println(s"$code: $k data symbols, $parityCount parity symbols, symbols of $m bits. " +
    s"Building the hardware simulation (${if (useVerilator) "Verilator" else "Treadle"}) ...")
  val annotations = if (useVerilator) Seq(VerilatorBackendAnnotation) else Seq()
  RawTester.test(new RsPair(code), annotations) { c =>
    println("Ready. Type help for the commands.\n")
    // anything typed while the simulation was still being built is thrown away, it would be glued to the first command
    if (interactive) while (System.in.available() > 0) System.in.read()
    var go = true
    for (cmd <- commands if go) { println("rs> " + cmd); go = run(c, cmd); println() }
    if (commands.isEmpty) {
      while (go) {
        if (interactive) { print("rs> "); Console.flush() }
        val line = StdIn.readLine()
        if (line == null) go = false
        else {
          if (!interactive) println("rs> " + line)
          go = run(c, line)
          println()
        }
      }
    }
  }
}
