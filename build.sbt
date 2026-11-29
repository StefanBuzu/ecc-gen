scalacOptions ++= Seq(
  "-deprecation",
  "-feature",
  "-unchecked",
  "-language:reflectiveCalls",
)

scalaVersion := "2.13.16"
val chiselVersion = "6.7.0"
addCompilerPlugin("org.chipsalliance" % "chisel-plugin" % chiselVersion cross CrossVersion.full)
libraryDependencies += "org.chipsalliance" %% "chisel" % chiselVersion
libraryDependencies += "edu.berkeley.cs" %% "chiseltest" % "6.0.0" % Test

// `sbt run` generates the encoders and decoders; other generators are started
// with `sbt "runMain ecc.EccMemoryGen"`
Compile / mainClass := Some("ecc.HammingGen")

// The formal tests (Z3) take long. `sbt test` skips them, `sbt -Dformal=true test` runs only them.
Test / testOptions += {
  if (sys.props.contains("formal")) Tests.Argument(TestFrameworks.ScalaTest, "-n", "ecc.Formal")
  else Tests.Argument(TestFrameworks.ScalaTest, "-l", "ecc.Formal")
}
