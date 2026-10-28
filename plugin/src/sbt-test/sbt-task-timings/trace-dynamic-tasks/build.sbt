ThisBuild / scalaVersion := "2.12.20"

// A taskDyn task exercises the anonymous-continuation naming path AND the duplication behaviour:
// its dynamically-created continuation must still resolve to the named task (not '<anon-...>'), and
// the single scoped key can run as several Task nodes — so it appears as MULTIPLE slices in the trace.
val dynTask            = taskKey[Unit]("A Def.taskDyn task that produces a continuation at runtime")
val runIt              = taskKey[Unit]("Entry point that triggers the dynamic task")
val verifyDynamicTasks = taskKey[Unit]("Compare the produced trace against the expected file")

lazy val root = (project in file("."))
  .settings(
    dynTask := Def.taskDyn {
      Thread.sleep(50)
      Def.task { Thread.sleep(50) }
    }.value,

    runIt := {
      dynTask.value
      Thread.sleep(20)
    },

    verifyDynamicTasks := {
      val log = streams.value.log
      val baseDir = baseDirectory.value

      def fail(msg: String): Unit = {
        log.error(s"[verifyDynamicTasks] $msg")
        sys.error(s"[verifyDynamicTasks] $msg")
      }

      val propKey = "sbt.task.timings.last.trace"
      if (!sys.props.contains(propKey)) fail(s"System property '$propKey' is not set. Did you run runIt first?")
      val traceFile = new java.io.File(sys.props(propKey))
      if (!traceFile.exists()) fail(s"Trace file does not exist: ${traceFile.getAbsolutePath}")

      val actual = TraceCompare.fromTraceFile(traceFile)

      val expectedFile =
        if (sbtVersion.value.startsWith("1.")) "expected-trace.json" else "expected-trace-sbt2.json"
      val expected = TraceCompare.readExpected(new java.io.File(baseDir, expectedFile))
      val diffs = TraceCompare.diff(expected, actual, TimingBounds.forSbt(sbtVersion.value))

      if (diffs.nonEmpty) {
        diffs.foreach(d => log.error(s"[verifyDynamicTasks] $d"))
        fail(s"FAILED with ${diffs.size} diff(s) against $expectedFile: ${diffs.mkString("; ")}")
      } else {
        log.info("[verifyDynamicTasks] PASSED - trace matches the expected file")
      }
    }
  )
