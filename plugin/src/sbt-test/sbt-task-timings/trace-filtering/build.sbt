ThisBuild / scalaVersion := "2.12.20"

// Each scenario gets its own task keys AND distinct sleep constants: sbt 2's task cache is
// content-addressed, so a re-run of the same key or even a new key with a byte-identical
// body becomes a disk-cache hit that skips the Thread.sleep work.
val flipTaskUs            = taskKey[Unit]("Scenario 1: a 50ms task whose trace inclusion depends on the unit")
val anchorTaskUs          = taskKey[Unit]("Scenario 1: a 200ms task that survives both unit configs (positive control)")
val runUnitUs             = taskKey[Unit]("Scenario 1: entry point that triggers flipTaskUs and anchorTaskUs")
val flipTaskMs            = taskKey[Unit]("Scenario 2: a 60ms task whose trace inclusion depends on the unit")
val anchorTaskMs          = taskKey[Unit]("Scenario 2: a 210ms task that survives both unit configs (positive control)")
val runUnitMs             = taskKey[Unit]("Scenario 2: entry point that triggers flipTaskMs and anchorTaskMs")
val configMicros          = taskKey[Unit]("Set sbt.task.timings.unit=us, threshold=100")
val configMillis          = taskKey[Unit]("Set sbt.task.timings.unit=ms, threshold=100")
val verifyMicrosKeepsFlip = taskKey[Unit]("unit=us, threshold=100: flipTaskUs (50ms=50000us) KEPT, anchorTaskUs kept")
val verifyMillisDropsFlip = taskKey[Unit]("unit=ms, threshold=100: flipTaskMs (60ms=60) DROPPED, anchorTaskMs kept")

def expectedFileName(base: String, sbtV: String): String =
  if (sbtV.startsWith("1.")) s"$base.json" else s"$base-sbt2.json"

// Verify the latest trace against a committed expected file. `strict` forbids unexpected scoped keys.
def verifyTrace(log: sbt.util.Logger, baseDir: java.io.File, tag: String, expectedFile: String, strict: Boolean, bounds: TimingBounds): Unit = {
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
  val diffs = TraceCompare.diff(expected, actual, bounds, strict)
  if (diffs.nonEmpty) {
    diffs.foreach(d => log.error(s"[$tag] $d"))
    fail(s"FAILED with ${diffs.size} diff(s) against $expectedFile: ${diffs.mkString("; ")}")
  } else {
    log.info(s"[$tag] PASSED - trace matches $expectedFile")
  }
}

lazy val root = (project in file("."))
  .settings(
    flipTaskUs   := { Thread.sleep(50) },
    anchorTaskUs := { Thread.sleep(200) },
    runUnitUs := {
      flipTaskUs.value
      anchorTaskUs.value
    },

    flipTaskMs   := { Thread.sleep(60) },
    anchorTaskMs := { Thread.sleep(210) },
    runUnitMs := {
      flipTaskMs.value
      anchorTaskMs.value
    },

    configMicros := {
      System.setProperty("sbt.task.timings.unit", "us")
      System.setProperty("sbt.task.timings.threshold", "100")
    },
    configMillis := {
      System.setProperty("sbt.task.timings.unit", "ms")
      System.setProperty("sbt.task.timings.threshold", "100")
    },

    // non-strict: at unit=us fine plumbing also survives, so only assert flipTaskUs + anchorTaskUs kept.
    verifyMicrosKeepsFlip := verifyTrace(
      streams.value.log, baseDirectory.value, "verifyMicrosKeepsFlip",
      expectedFileName("expected-micros", sbtVersion.value), strict = false, TimingBounds.forSbt(sbtVersion.value)),

    verifyMillisDropsFlip := verifyTrace(
      streams.value.log, baseDirectory.value, "verifyMillisDropsFlip",
      expectedFileName("expected-millis", sbtVersion.value), strict = true, TimingBounds.forSbt(sbtVersion.value))
  )
