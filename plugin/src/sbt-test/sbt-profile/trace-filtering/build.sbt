ThisBuild / scalaVersion := "2.12.20"

val flipTask            = taskKey[Unit]("A 50ms task whose trace inclusion depends on the unit")
val anchorTask          = taskKey[Unit]("A 200ms task that survives both unit configs (positive control)")
val runUnit             = taskKey[Unit]("Entry point that triggers flipTask and anchorTask")
val configMicros        = taskKey[Unit]("Set sbt.task.timings.unit=us, threshold=100")
val configMillis        = taskKey[Unit]("Set sbt.task.timings.unit=ms, threshold=100")
val verifyMicrosKeepsFlip = taskKey[Unit]("unit=us, threshold=100: flipTask (50ms=50000us) KEPT, anchorTask kept")
val verifyMillisDropsFlip = taskKey[Unit]("unit=ms, threshold=100: flipTask (50ms=50) DROPPED, anchorTask kept")

// Verify the latest trace against a committed expected file. `strict` forbids unexpected scoped keys.
def verifyTrace(log: sbt.util.Logger, baseDir: java.io.File, tag: String, expectedFile: String, strict: Boolean): Unit = {
  def fail(msg: String): Unit = {
    log.error(s"[$tag] $msg")
    sys.error(s"[$tag] $msg")
  }

  val propKey = "sbt.profile.last.trace"
  if (!sys.props.contains(propKey)) fail(s"System property '$propKey' is not set. Did you run a task first?")
  val traceFile = new java.io.File(sys.props(propKey))
  if (!traceFile.exists()) fail(s"Trace file does not exist: ${traceFile.getAbsolutePath}")

  val actual = TraceCompare.fromTraceFile(traceFile)

  val expected = TraceCompare.readExpected(new java.io.File(baseDir, expectedFile))
  val diffs = TraceCompare.diff(expected, actual, strict)
  if (diffs.nonEmpty) {
    diffs.foreach(d => log.error(s"[$tag] $d"))
    fail(s"FAILED with ${diffs.size} diff(s) against $expectedFile: ${diffs.mkString("; ")}")
  } else {
    log.info(s"[$tag] PASSED - trace matches $expectedFile")
  }
}

lazy val root = (project in file("."))
  .settings(
    flipTask   := { Thread.sleep(50) },
    anchorTask := { Thread.sleep(200) },
    runUnit := {
      flipTask.value
      anchorTask.value
    },

    configMicros := {
      System.setProperty("sbt.task.timings.unit", "us")
      System.setProperty("sbt.task.timings.threshold", "100")
    },
    configMillis := {
      System.setProperty("sbt.task.timings.unit", "ms")
      System.setProperty("sbt.task.timings.threshold", "100")
    },

    // non-strict: at unit=us fine plumbing also survives, so only assert flipTask + anchorTask kept.
    verifyMicrosKeepsFlip := verifyTrace(
      streams.value.log, baseDirectory.value, "verifyMicrosKeepsFlip", "expected-micros.json", strict = false),

    verifyMillisDropsFlip := verifyTrace(
      streams.value.log, baseDirectory.value, "verifyMillisDropsFlip", "expected-millis.json", strict = true)
  )
