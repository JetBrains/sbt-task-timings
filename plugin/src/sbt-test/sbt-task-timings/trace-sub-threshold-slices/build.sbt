ThisBuild / scalaVersion := "2.12.20"

// The threshold is applied to a scoped key's total time, not to each slice. So a key is kept when the
// SUM of all its slices clears the threshold — and then every slice is emitted, even ones that alone
// fall below it. sumGateDyn (a Def.taskDyn: 150ms body + 50ms continuation, one key) sums to ~200ms,
// clearing threshold=100 at unit=ms; the test asserts the sub-threshold 50ms continuation is still traced.
val sumGateDyn    = taskKey[Unit]("A Def.taskDyn (150ms body above threshold + 50ms continuation below it) whose key sums above the threshold")
val runSumGate    = taskKey[Unit]("Entry point that triggers sumGateDyn")
val config        = taskKey[Unit]("Set sbt.task.timings.unit=ms, threshold=100")
val verifySumGate = taskKey[Unit]("unit=ms, threshold=100: sumGateDyn key sums >100 -> ALL its instances present (incl. the sub-threshold 50ms continuation)")

def verifyTrace(log: sbt.util.Logger, baseDir: java.io.File, tag: String, expectedFile: String, bounds: TimingBounds): Unit = {
  def fail(msg: String): Unit = {
    log.error(s"[$tag] $msg")
    sys.error(s"[$tag] $msg")
  }

  val propKey = "sbt.task.timings.last.trace"
  if (!sys.props.contains(propKey)) fail(s"System property '$propKey' is not set. Did you run a task first?")
  val traceFile = new java.io.File(sys.props(propKey))
  if (!traceFile.exists()) fail(s"Trace file does not exist: ${traceFile.getAbsolutePath}")

  val actual = TraceCompare.fromTraceFile(traceFile)

  val expected = TraceCompare.readExpected(new java.io.File(baseDir, expectedFile))
  val diffs = TraceCompare.diff(expected, actual, bounds, strict = true)
  if (diffs.nonEmpty) {
    diffs.foreach(d => log.error(s"[$tag] $d"))
    fail(s"FAILED with ${diffs.size} diff(s) against $expectedFile: ${diffs.mkString("; ")}")
  } else {
    log.info(s"[$tag] PASSED - trace matches $expectedFile")
  }
}

lazy val root = (project in file("."))
  .settings(
    config := {
      System.setProperty("sbt.task.timings.unit", "ms")
      System.setProperty("sbt.task.timings.threshold", "100")
    },

    sumGateDyn := Def.taskDyn {
      Thread.sleep(150)
      Def.task { Thread.sleep(50) }
    }.value,
    runSumGate := { sumGateDyn.value },

    verifySumGate := verifyTrace(
      streams.value.log, baseDirectory.value, "verifySumGate",
      if (sbtVersion.value.startsWith("1.")) "expected-trace.json" else "expected-trace-sbt2.json",
      TimingBounds.forSbt(sbtVersion.value)
    )
  )
