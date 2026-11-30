package ecc.rs

import _root_.circt.stage.ChiselStage

/** Generate the Reed-Solomon encoders and decoders for synthesis, `sbt "runMain ecc.rs.RsSynthGen"`.
  *
  * The files go to `generated/synth_rs`. Then `python scripts/synth_rs.py` measures them.
  * The modules have registers at the outputs and inside, so no wrapper is needed.
  */
object RsSynthGen extends App {
  // symbol size m and corrected symbols t
  val codes = Seq((3, 1), (4, 2), (5, 3), (6, 4), (8, 8))
  for ((m, t) <- codes) {
    val code = RsCode(m, t)
    println(code)
    // no local variables in the Verilog: Yosys cannot read the ones firtool uses by default
    ChiselStage.emitSystemVerilogFile(new RsEncoder(code), Array("--target-dir", "generated/synth_rs"), RsVerilog.yosysFriendly)
    ChiselStage.emitSystemVerilogFile(new RsDecoder(code), Array("--target-dir", "generated/synth_rs"), RsVerilog.yosysFriendly)
  }
}
