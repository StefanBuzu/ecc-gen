package ecc

import org.scalatest.Tag

/** Marks the formal verification tests. They take a long time (the proofs run in a solver, up to
  * an hour in total), so `sbt test` skips them. Run them with `sbt -Dformal=true test`, Z3 must be on the PATH.
  */
object FormalTag extends Tag("ecc.Formal")
