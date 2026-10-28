ThisBuild / scalaVersion := "2.12.20"

// Task key declarations
val dynTask      = taskKey[Unit]("A task using Def.taskDyn to create anonymous continuations")
val plainTask    = taskKey[Unit]("A plain task for baseline comparison")
val triggerAll   = taskKey[Unit]("Top-level task that triggers the full graph")
val verifyTimings = taskKey[Unit]("Verify the timing report against expected-timings.json")

// sub project – single scoped dynTask + plainTask
lazy val sub = (project in file("sub"))
  .settings(
    name := "sub",
    Compile / dynTask := Def.taskDyn {
      Thread.sleep(30)
      Def.task { Thread.sleep(20) }
    }.value,
    plainTask := { Thread.sleep(80) }
  )

// root project – task implementations + verification
lazy val root = (project in file("."))
  .aggregate(sub)
  .settings(
    // Two scoped dynTask variants in root. Expected durations in expected-timings.json:
    //   dyntask   count=3, duration=330ms (180+100+50), min=50, max=180
    //   plaintask count=2, duration=200ms (120+80)
    Compile / dynTask := Def.taskDyn {
      Thread.sleep(100)
      Def.task { Thread.sleep(80) }
    }.value,
    Test / dynTask := Def.taskDyn {
      Thread.sleep(60)
      Def.task { Thread.sleep(40) }
    }.value,

    plainTask := { Thread.sleep(120) },

    // triggerAll is the entry point – pulls in the full dependency graph
    triggerAll := {
      (Compile / dynTask).value
      (Test / dynTask).value
      (sub / Compile / dynTask).value
      plainTask.value
      (sub / plainTask).value
      Thread.sleep(60)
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
        fail(s"System property '$propKey' is not set. Did you run triggerAll first?")

      val reportFile = new java.io.File(sys.props(propKey))
      if (!reportFile.exists()) fail(s"Report file does not exist: ${reportFile.getAbsolutePath}")

      val report = sbt.tasktimings.impl.TimingReport.read(reportFile)
      if (report.entries.isEmpty) fail(s"No entries found in timing report: ${reportFile.getAbsolutePath}")
      log.info(s"[verifyTimings] Parsed ${report.entries.size} entries from plugin report.")

      val expected = TimingCompare.readExpected(new java.io.File(baseDir, "expected-timings.json"))
      val diffs = TimingCompare.anonEntries(report) ++
        TimingCompare.diff(expected, report, TimingBounds.forSbt(sbtVersion.value))

      if (diffs.nonEmpty) {
        diffs.foreach(d => log.error(s"[verifyTimings] $d"))
        fail(s"FAILED with ${diffs.size} diff(s) against expected-timings.json: ${diffs.mkString("; ")}")
      } else {
        log.info("[verifyTimings] PASSED - all labels, counts, durations, and anon-attribution verified.")
      }
    }
  )
