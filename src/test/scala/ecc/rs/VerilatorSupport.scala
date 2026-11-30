package ecc.rs

import chiseltest._

import scala.sys.process._
import scala.util.Try

/** Verilator is much faster than the default simulator (Treadle) for the big designs, but it has to be installed (ChiselTest works
  * with versions up to 5.48). Tests that are too slow without it use [[annotations]] and tests that need it check [[installed]].
  */
object VerilatorSupport {
  lazy val installed: Boolean = Try(Seq("verilator", "--version").!!(ProcessLogger(_ => ()))).isSuccess

  /** The Verilator backend if it is installed, otherwise the default simulator. */
  def annotations = if (installed) Seq(VerilatorBackendAnnotation) else Seq()
}
