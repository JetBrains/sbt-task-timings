ThisBuild / scalaVersion := "2.12.20"

val bigTask               = taskKey[Unit]("A long task (20s), well above any threshold we test")
val smallTask             = taskKey[Unit]("A short task (2s) whose inclusion depends on the unit/threshold")
val runTasks              = taskKey[Unit]("Runs both profiled tasks so the plugin writes a report")
val configSecondsT5       = taskKey[Unit]("Set sbt.task.timings.unit=s, threshold=5")
val configMillisT5        = taskKey[Unit]("Set sbt.task.timings.unit=ms, threshold=5")
val verifySecondsScenario = taskKey[Unit]("unit=s, threshold=5: bigTask present, smallTask excluded")
val verifyMillisScenario  = taskKey[Unit]("unit=ms, threshold=5: both tasks present")


def fail(log: sbt.util.Logger, msg: String): Nothing = {
  log.error(s"[verify] $msg")
  sys.error(s"[verify] $msg")
}

def latestReport(log: sbt.util.Logger): sbt.profile.plugin.impl.TimingReport = {
  val propKey = "sbt.profile.last.report"
  if (!sys.props.contains(propKey))
    fail(log, s"System property '$propKey' is not set. Did you run runTasks first?")
  val reportFile = new java.io.File(sys.props(propKey))
  if (!reportFile.exists()) fail(log, s"Report file does not exist: ${reportFile.getAbsolutePath}")
  sbt.profile.plugin.impl.TimingReport.read(reportFile)
}

// Assert the latest report is in `expectedUnit` and that every `present` label appears while
// every `absent` label does not. Collects all mismatches so a failure reports them together.
def assertReport(
    log: sbt.util.Logger,
    expectedUnit: String,
    present: Seq[String],
    absent: Seq[String]
): Unit = {
  val report = latestReport(log)

  if (report.unit != expectedUnit)
    fail(log, s"Expected report unit '$expectedUnit' but was '${report.unit}' (threshold=${report.threshold}).")

  val presentLabels = report.entries.map(_.name.toLowerCase).toSet
  val errors = scala.collection.mutable.ListBuffer.empty[String]

  present.foreach { label =>
    if (!presentLabels.contains(label.toLowerCase)) errors += s"'$label' expected PRESENT but was absent"
  }
  absent.foreach { label =>
    if (presentLabels.contains(label.toLowerCase)) errors += s"'$label' expected ABSENT but was present"
  }

  if (errors.nonEmpty)
    fail(log, s"FAILED (unit=${report.unit}, threshold=${report.threshold}): ${errors.mkString("; ")}. " +
      s"Report labels: ${presentLabels.mkString(", ")}")
  else
    log.info(s"[verify] PASSED (unit=${report.unit}, threshold=${report.threshold}): " +
      s"present=[${present.mkString(", ")}] absent=[${absent.mkString(", ")}]")
}

lazy val root = (project in file("."))
  .settings(
    bigTask   := { Thread.sleep(20000) },
    smallTask := { Thread.sleep(2000) },

    runTasks := {
      bigTask.value
      smallTask.value
    },

    // The plugin reads the unit/threshold fresh at report time, so setting them via a task
    // takes effect for every subsequent command's report.
    configSecondsT5 := {
      System.setProperty("sbt.task.timings.unit", "s")
      System.setProperty("sbt.task.timings.threshold", "5")
    },
    configMillisT5 := {
      System.setProperty("sbt.task.timings.unit", "ms")
      System.setProperty("sbt.task.timings.threshold", "5")
    },

    // unit=s, threshold=5: bigTask=20s > 5 (present), smallTask=2s <= 5 (excluded).
    verifySecondsScenario := assertReport(
      streams.value.log,
      expectedUnit = "sec",
      present = Seq("bigtask"),
      absent = Seq("smalltask")
    ),

    // unit=ms, threshold=5: bigTask=20000ms and smallTask=2000ms are both > 5 (present).
    // Same threshold number as above but a different unit flips smallTask's classification.
    verifyMillisScenario := assertReport(
      streams.value.log,
      expectedUnit = "ms",
      present = Seq("bigtask", "smalltask"),
      absent = Seq.empty
    )
  )
