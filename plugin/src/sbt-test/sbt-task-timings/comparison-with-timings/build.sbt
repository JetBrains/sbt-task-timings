ThisBuild / scalaVersion := "2.12.20"

// Task key declarations
val slowTask      = taskKey[Unit]("A slow task used across multiple scopes")
val mediumTask    = taskKey[Unit]("A medium-duration task")
val fastTask      = taskKey[Unit]("A fast task scoped under slowTask")
val runAll        = taskKey[Unit]("Top-level task that triggers the full graph")
val verifyTimings = taskKey[Unit]("Verify the timing report against expected-timings.json")

// sub project – single scoped task
lazy val sub = (project in file("sub"))
  .settings(
    name := "sub",
    Compile / slowTask := { Thread.sleep(100) }
  )

// root project – task implementations + verification
lazy val root = (project in file("."))
  .aggregate(sub)
  .settings(
    // Two scoped slowTask variants in root. Expected durations in expected-timings.json:
    //   slowtask count=3, duration=450ms (200+150+100), min=100, max=200
    Compile / slowTask := { Thread.sleep(200) },
    Test    / slowTask := { Thread.sleep(150) },

    // mediumTask depends on root / Compile / slowTask
    mediumTask := {
      (Compile / slowTask).value
      Thread.sleep(250)
    },

    // fastTask scoped under slowTask; depends on root / Test / slowTask
    slowTask / fastTask := {
      (Test / slowTask).value
      Thread.sleep(80)
    },

    // runAll is the entry point – pulls in the full dependency graph
    runAll := {
      mediumTask.value
      (Test / slowTask).value
      (slowTask / fastTask).value
      (sub / Compile / slowTask).value
      Thread.sleep(300)
    },

    verifyTimings := {
      val log = streams.value.log
      val baseDir = baseDirectory.value

      // sbt does not print a bare sys.error message inline (it's deferred to `last`), so always
      // log the reason first — log output is forwarded to the scripted console.
      def fail(msg: String): Unit = {
        log.error(s"[verifyTimings] $msg")
        sys.error(s"[verifyTimings] $msg")
      }

      val propKey = "sbt.task.timings.last.report"
      if (!sys.props.contains(propKey))
        fail(s"System property '$propKey' is not set. Did you run runAll first?")

      val reportFile = new java.io.File(sys.props(propKey))
      if (!reportFile.exists()) fail(s"Report file does not exist: ${reportFile.getAbsolutePath}")

      val report = sbt.tasktimings.impl.TimingReport.read(reportFile)
      if (report.entries.isEmpty) fail(s"No entries found in timing report: ${reportFile.getAbsolutePath}")
      log.info(s"[verifyTimings] Parsed ${report.entries.size} entries from plugin report.")

      val expected = TimingCompare.readExpected(new java.io.File(baseDir, "expected-timings.json"))
      val diffs = TimingCompare.diff(expected, report, TimingBounds.forSbt(sbtVersion.value))

      if (diffs.nonEmpty) {
        diffs.foreach(d => log.error(s"[verifyTimings] $d"))
        fail(s"FAILED with ${diffs.size} diff(s) against expected-timings.json: ${diffs.mkString("; ")}")
      } else {
        log.info("[verifyTimings] PASSED - all labels, counts, and durations verified.")
      }
    }
  )
