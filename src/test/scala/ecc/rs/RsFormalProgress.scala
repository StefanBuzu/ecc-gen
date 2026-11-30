package ecc.rs

import chiseltest._
import chiseltest.formal._
import org.scalatest.flatspec.AnyFlatSpec

import java.io.{File, FileWriter}
import java.time.LocalTime
import scala.jdk.CollectionConverters._

/** What the Reed-Solomon formal proofs are doing, at every moment. No time limit, nothing is stopped.
  *
  * Z3 gives no progress while it works, and a proof that never ends tells nothing. So every proof is its own test suite, and the
  * suites run in parallel: one hard proof does not hold up the others. While they run:
  *  - every proof prints a line when it starts and when it ends, with the time, and the reason when it stops without proving anything
  *    (the whole message of the exception, a counterexample is printed in full),
  *  - every 30 seconds a STATUS line says which proofs are running, for how long, and the CPU time of every Z3 process,
  *  - every row goes to generated/formal_progress.csv.
  *
  * Even more is written by the wrapper around z3 (scripts/z3_shim.py, put in front of z3 on the PATH): every check-sat, every answer
  * with the time it took, the exit code of Z3 or the signal that killed it, what Z3 says itself at verbose level 5, and the whole problem.
  *
  * Run all of them with `sbt -Dformal=true "testOnly ecc.rs.FormalProgress*"` (needs z3 on the PATH). One of them, for example
  * `sbt -Dformal=true "testOnly ecc.rs.FormalProgressAssoc5"`.
  */
object FormalStatus {
  private val running = new java.util.concurrent.ConcurrentHashMap[String, java.lang.Long]()
  private var heartbeatStarted = false
  private val csv = new File("generated/formal_progress.csv")

  def now: String = LocalTime.now().withNano(0).toString
  def log(msg: String): Unit = { println(s"[$now] $msg"); Console.out.flush() }

  private def z3Processes = ProcessHandle.current().descendants().iterator().asScala
    .filter(p => p.info().command().orElse("").toLowerCase.contains("z3")).toSeq

  /** One line: the proofs that are running and for how long, and the Z3 processes with their CPU time. */
  def status(): Unit = {
    val t = System.nanoTime()
    val proofs = running.asScala.toSeq.sortBy(_._2.longValue).map { case (n, s) => f"$n (${(t - s.longValue) / 1e9}%.0f s)" }
    val z3 = z3Processes.map { p =>
      val cpu = p.info().totalCpuDuration()
      s"pid ${p.pid} CPU ${if (cpu.isPresent) cpu.get.toSeconds.toString else "?"} s"
    }
    log(s"STATUS ${proofs.size} proof(s) running: ${proofs.mkString("; ")} | z3: ${if (z3.isEmpty) "none" else z3.mkString("; ")}")
  }

  private def startHeartbeat(): Unit = {
    val t = new Thread(() => while (true) { Thread.sleep(30000); status() })
    t.setDaemon(true)
    t.start()
  }

  private def record(name: String, outcome: String, seconds: Double): Unit = synchronized {
    csv.getParentFile.mkdirs()
    val w = new FileWriter(csv, true)
    try w.write("\"" + name + "\"," + outcome.replace(",", ";") + "," + "%.1f".format(seconds) + "\n") finally w.close()
  }

  /** Runs one proof, as long as it takes. Returns "PROVED" or "STOPPED: ...". */
  def prove(name: String)(body: => Unit): String = {
    log(s"START   $name")
    val t0 = System.nanoTime()
    synchronized { running.put(name, t0); if (!heartbeatStarted) { heartbeatStarted = true; startHeartbeat() } }
    val outcome =
      try { body; "PROVED" }
      catch {
        case e: Throwable =>
          val kind = e.getClass.getSimpleName
          log(s"STOPPED $name: $kind. The whole message:")
          String.valueOf(e.getMessage).split("\n").take(40).foreach(l => log("        " + l))
          if (String.valueOf(e.getMessage).contains("EOF")) {
            log("        (the Z3 process closed its output without an answer: it crashed, ran out of memory or was stopped. " +
              "Its exit code is in the *.events.log of the z3 wrapper, what it said in *.z3stderr.log)")
          }
          s"STOPPED: $kind"
      }
    running.remove(name)
    val seconds = (System.nanoTime() - t0) / 1e9
    log(f"END     $name -> $outcome after $seconds%.1f s")
    record(name, outcome, seconds)
    outcome
  }
}

/** The field axioms of the multiplier in GF(2^m), for every operand. The associativity is the hardest, so it is its own suite. */
abstract class FieldProof(m: Int, axioms: Seq[String]) extends AnyFlatSpec with ChiselScalatestTester with Formal {
  s"The multiplier of GF(2^$m)" should s"satisfy ${axioms.mkString(", ")}" taggedAs ecc.FormalTag in {
    for (axiom <- axioms)
      FormalStatus.prove(s"GF(2^$m) $axiom") { verify(new GfAxiom(m, axiom), Seq(BoundedCheck(1), Z3EngineAnnotation)) }
  }
}
object FieldAxioms { val easy = Seq("identity", "commutative", "distributive", "inverse", "constants") }

class FormalProgressEasy2 extends FieldProof(2, FieldAxioms.easy)
class FormalProgressEasy3 extends FieldProof(3, FieldAxioms.easy)
class FormalProgressEasy4 extends FieldProof(4, FieldAxioms.easy)
class FormalProgressEasy5 extends FieldProof(5, FieldAxioms.easy)
class FormalProgressEasy6 extends FieldProof(6, FieldAxioms.easy)
class FormalProgressEasy7 extends FieldProof(7, FieldAxioms.easy)
class FormalProgressEasy8 extends FieldProof(8, FieldAxioms.easy)

class FormalProgressAssoc2 extends FieldProof(2, Seq("associative"))
class FormalProgressAssoc3 extends FieldProof(3, Seq("associative"))
class FormalProgressAssoc4 extends FieldProof(4, Seq("associative"))
class FormalProgressAssoc5 extends FieldProof(5, Seq("associative"))
class FormalProgressAssoc6 extends FieldProof(6, Seq("associative"))
class FormalProgressAssoc7 extends FieldProof(7, Seq("associative"))
class FormalProgressAssoc8 extends FieldProof(8, Seq("associative"))

/** The encoder only outputs code words: all syndromes of an encoded word are zero. */
abstract class EncoderProof(code: RsCode) extends AnyFlatSpec with ChiselScalatestTester with Formal {
  s"The encoder of RS(${code.n},${code.k})" should "output only code words, for every data word" taggedAs ecc.FormalTag in {
    FormalStatus.prove(s"encoder RS(${code.n},${code.k}) outputs only code words") {
      verify(new EncoderOutputIsCodeword(code), Seq(BoundedCheck(3), Z3EngineAnnotation))
    }
  }
}
class FormalProgressEncoder75 extends EncoderProof(RsCode(3, 1))
class FormalProgressEncoder73 extends EncoderProof(RsCode(3, 2))
class FormalProgressEncoder1511 extends EncoderProof(RsCode(4, 2))

/** The decoder corrects every error pattern of `count` wrong symbols, for every data word, position and value. */
abstract class DecoderProof(code: RsCode, count: Int) extends AnyFlatSpec with ChiselScalatestTester with Formal {
  s"The decoder of RS(${code.n},${code.k})" should s"correct every pattern of $count wrong symbol(s)" taggedAs ecc.FormalTag in {
    val depth = code.n + 2 * code.t + 8 // clock cycles: the result is there after n + 2t + 4
    FormalStatus.prove(s"decoder RS(${code.n},${code.k}) $count wrong symbol(s), $depth cycles") {
      verify(new DecoderCorrectsErrors(code, count), Seq(BoundedCheck(depth), Z3EngineAnnotation))
    }
  }
}
class FormalProgressDecoder75x1 extends DecoderProof(RsCode(3, 1), 1)
class FormalProgressDecoder73x1 extends DecoderProof(RsCode(3, 2), 1)
class FormalProgressDecoder73x2 extends DecoderProof(RsCode(3, 2), 2)
