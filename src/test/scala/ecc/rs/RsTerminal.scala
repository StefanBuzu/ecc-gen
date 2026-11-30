package ecc.rs

import chisel3._
import chiseltest._
import chiseltest.RawTester

import scala.io.StdIn
import scala.util.Random

/** Reed-Solomon encoder and decoder hardware in a terminal session: type symbols in, see what the simulated hardware gives.
  *
  * One simulation of the generated RsEncoder and RsDecoder stays open and you type commands (symbols are hex):
  * {{{
  * encode example          data in, code word out (also: encode 03 0a 11 ..., encode example2, encode random)
  * flip 4:05 10:1f         changes symbols of the last code word: position:value, the value is XORed in (flip random 2: 2 random symbols)
  * decode                  decodes the changed word (or the last code word). Also: decode 11 18 11 05 ...
  * help, quit
  * }}}
  *
  * It is started with scripts/rs_terminal.sh, for example `scripts/rs_terminal.sh --code 5,3 --verilator`
  * (RS(31,25), simulated with Verilator). Options: `--code m,t` (default 4,2), `--verilator`, `--no-color`,
  * `--cmd "encode example"` (run this command first, can be repeated). Without --cmd the commands are read from the keyboard or a pipe.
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

  // ---- the examples, the same as in the browser viewer ----
  val example1 = Seq.tabulate(k)(i => (7 * i + 3) % code.gf.size)
  val example2 = Seq.tabulate(k)(i => (13 * i + i * i + 5) % code.gf.size)
  val rnd = new Random(1)

  /** Reads symbols in hex. A message is returned for text that does not fit. */
  def parse(tokens: Seq[String], count: Int): Either[String, Seq[Int]] = {
    val parts = if (tokens.length == 1 && width == 1 && tokens.head.length > 1) tokens.head.map(_.toString) else tokens
    val max = code.gf.size - 1
    val bad = parts.filter(p => !p.matches("[0-9a-fA-F]+") || Integer.parseInt(p, 16) > max)
    if (bad.nonEmpty) Left(s"A symbol has $m bits, so only the hex values 0 to ${sym(max)} are allowed. ${bad.take(3).mkString(" ")} cannot be used.")
    else if (parts.length != count) Left(s"Type exactly $count symbols, you typed ${parts.length}.")
    else Right(parts.map(Integer.parseInt(_, 16)))
  }

  // ---- the session state ----
  var lastData: Option[Seq[Int]] = None
  var lastWord: Option[Seq[Int]] = None // the last code word from the encoder
  var damaged: Option[Seq[Int]] = None // the last code word after `flip`

  def encodeCommand(c: RsPair, args: Seq[String]): Unit = {
    val data: Either[String, Seq[Int]] = args match {
      case Seq() | Seq("example") => Right(example1)
      case Seq("example2") => Right(example2)
      case Seq("random") => Right(Seq.fill(k)(rnd.nextInt(code.gf.size)))
      case other => parse(other, k)
    }
    data match {
      case Left(msg) => println(red(msg))
      case Right(d) =>
        c.enc.out.ready.poke(true.B)
        d.indices.foreach(i => c.enc.in.bits(i).poke(d(i).U))
        c.enc.in.valid.poke(true.B)
        c.clock.step()
        c.enc.in.valid.poke(false.B)
        val valid = c.enc.out.valid.peek().litToBoolean
        val word = c.enc.out.bits.map(_.peek().litValue.toInt)
        c.clock.step()
        lastData = Some(d); lastWord = Some(word); damaged = None
        println(label("data in") + blue(plainWord(d)))
        println(label("code word out") + split(word))
        println(orange(s"orange = $parityCount parity symbols added") + ", " + blue("blue = the data, unchanged") + s". out_valid = $valid")
    }
  }

  def flipCommand(args: Seq[String]): Unit = {
    val base = lastWord
    def show(w: Seq[Int]): Unit = {
      damaged = Some(w)
      println(label("received word") + split(w))
      val changed = w.indices.count(i => w(i) != base.get(i))
      println(s"$changed symbol(s) changed compared with the code word. The code corrects up to $t.")
    }
    if (base.isEmpty) println(red("Nothing to change yet, run encode first."))
    else args match {
      case Seq("random", count) if count.matches("[0-9]+") && count.toInt <= n =>
        val positions = rnd.shuffle((0 until n).toList).take(count.toInt)
        show(positions.foldLeft(base.get)((w, p) => w.updated(p, w(p) ^ (1 + rnd.nextInt(code.gf.size - 1)))))
      case Seq() => println(red(s"Type position:value pairs, for example flip 4:05 10:1f (positions 0 to ${n - 1}, values in hex), or flip random 2."))
      case _ =>
        val pairs = args.map(_.split(":")).map {
          case Array(p, v) if p.matches("[0-9]+") && v.matches("[0-9a-fA-F]+") => Right((p.toInt, Integer.parseInt(v, 16)))
          case _ => Left("not understood")
        }
        val bad = pairs.zip(args).collect { case (Left(_), a) => a }
        val outOfRange = pairs.collect { case Right((p, v)) if p >= n || v > code.gf.size - 1 || v == 0 => s"$p:${sym(v)}" }
        if (bad.nonEmpty) println(red("Not understood: " + bad.mkString(" ") + ". Use position:value, for example 4:05."))
        else if (outOfRange.nonEmpty) println(red(s"Out of range: ${outOfRange.mkString(" ")}. Positions are 0 to ${n - 1}, values 1 to ${sym(code.gf.size - 1)} in hex."))
        else show(pairs.collect { case Right(x) => x }.foldLeft(base.get) { case (word, (p, v)) => word.updated(p, word(p) ^ v) })
    }
  }

  def decodeCommand(c: RsPair, args: Seq[String]): Unit = {
    val word: Either[String, Seq[Int]] =
      if (args.nonEmpty) parse(args, n)
      else damaged.orElse(lastWord).toRight("Nothing to decode yet, run encode first, or type the whole word: decode 11 18 ...")
    word match {
      case Left(msg) => println(red(msg))
      case Right(w) =>
        var cycles = 0
        c.dec.out.ready.poke(false.B)
        w.indices.foreach(i => c.dec.in.bits(i).poke(w(i).U))
        c.dec.in.valid.poke(true.B)
        c.clock.step()
        c.dec.in.valid.poke(false.B)
        while (!c.dec.out.valid.peek().litToBoolean && cycles < n + 4 * t + 100) { c.clock.step(); cycles += 1 }
        val data = c.dec.out.bits.data.map(_.peek().litValue.toInt)
        val errors = c.dec.out.bits.errors.peek().litValue.toInt
        val uncorrectable = c.dec.out.bits.uncorrectable.peek().litToBoolean
        c.dec.out.ready.poke(true.B)
        c.clock.step()
        c.dec.out.ready.poke(false.B)
        println(label("received word") + split(w))
        println(label("decoded data") + blue(plainWord(data)))
        println(label("result") + (if (uncorrectable) red("UNCORRECTABLE") + ", the data is returned as received"
        else if (errors == 0) green("no error found") else green(s"corrected $errors wrong symbol" + (if (errors == 1) "" else "s"))))
        lastData.foreach { sent =>
          println(label("same as sent?") + (if (data == sent) green("yes, the data is restored")
          else red("NO, wrong data" + (if (uncorrectable) "" else " and no warning"))))
        }
        println(label("clock cycles") + s"${cycles + 1} (n + 2t + 4 = ${n + 2 * t + 4} for a word with errors)")
    }
  }

  def help(): Unit = {
    println(
      s"""Commands (symbols are hex, ${m} bits each, code word = $parityCount parity symbols + $k data symbols = $n):
         |  encode example            encode the example data (also: encode example2, encode random, or $k symbols: encode 03 0a ...)
         |  flip 4:05 10:1f           change symbols of the last code word, position:value (the value is XORed in). flip random 2: 2 random symbols
         |  decode                    decode the changed word, or the last code word
         |  decode 11 18 ...          decode a whole word of $n symbols
         |  help, quit""".stripMargin)
  }

  /** Runs one command line. Returns false for quit. */
  def run(c: RsPair, line: String): Boolean = {
    val words = line.trim.split("[\\s,]+").filter(_.nonEmpty).toSeq
    words match {
      case Seq() => true
      case "quit" +: _ | "exit" +: _ => false
      case "help" +: _ => help(); true
      case "encode" +: a => encodeCommand(c, a); true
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
