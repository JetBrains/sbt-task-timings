ThisBuild / scalaVersion := "2.12.20"

// With -Dsbt.task.timings.trace.plumbing=true (the default), per scoped key, instances that are BOTH below a 10% share
// of the key's total AND below 1ms are rerouted to a synthetic "<thread> (plumbing)" track with
// cat=plumbing; everything else stays on its real thread track.
// plumbDyn (a Def.taskDyn: 150ms body + 50ms continuation + micro internal instances, one key) sums
// to ~200ms, clearing threshold=100 at unit=ms; body and continuation stay main (share >= 10%), the
// micro instances (sub-1ms, sub-10%) become plumbing.
val plumbDyn      = taskKey[Unit]("A Def.taskDyn (150ms body + 50ms continuation + micro plumbing instances) under one scoped key")
val runPlumb      = taskKey[Unit]("Entry point that triggers plumbDyn")
val configOff     = taskKey[Unit]("Set sbt.task.timings.unit=ms, threshold=100, sbt.task.timings.trace.plumbing=false")
val configOn      = taskKey[Unit]("Set sbt.task.timings.unit=ms, threshold=100, sbt.task.timings.trace.plumbing=true (the default)")
val verifyFlagOff = taskKey[Unit]("flag off: per-key summary matches, and NO plumbing cats/tids/tracks exist")
val verifyFlagOn  = taskKey[Unit]("flag on: SAME per-key summary (nothing dropped), micro instances routed to '(plumbing)' tracks")

def loadTrace(log: sbt.util.Logger, tag: String): java.io.File = {
  def fail(msg: String): Nothing = {
    log.error(s"[$tag] $msg")
    sys.error(s"[$tag] $msg")
  }
  val propKey = "sbt.task.timings.last.trace"
  if (!sys.props.contains(propKey)) fail(s"System property '$propKey' is not set. Did you run a task first?")
  val traceFile = new java.io.File(sys.props(propKey))
  if (!traceFile.exists()) fail(s"Trace file does not exist: ${traceFile.getAbsolutePath}")
  traceFile
}

def failOnDiffs(log: sbt.util.Logger, tag: String, diffs: Seq[String]): Unit =
  if (diffs.nonEmpty) {
    diffs.foreach(d => log.error(s"[$tag] $d"))
    sys.error(s"[$tag] FAILED with ${diffs.size} diff(s): ${diffs.mkString("; ")}")
  } else {
    log.info(s"[$tag] PASSED")
  }

def verifySummary(log: sbt.util.Logger, baseDir: java.io.File, tag: String, traceFile: java.io.File, expectedFile: String, bounds: TimingBounds): Unit = {
  val actual = TraceCompare.fromTraceFile(traceFile)
  val expected = TraceCompare.readExpected(new java.io.File(baseDir, expectedFile))
  failOnDiffs(log, tag, TraceCompare.diff(expected, actual, bounds, strict = true))
}

lazy val root = (project in file("."))
  .settings(
    configOff := {
      System.setProperty("sbt.task.timings.unit", "ms")
      System.setProperty("sbt.task.timings.threshold", "100")
      System.setProperty("sbt.task.timings.trace.plumbing", "false")
    },
    configOn := {
      System.setProperty("sbt.task.timings.unit", "ms")
      System.setProperty("sbt.task.timings.threshold", "100")
      System.setProperty("sbt.task.timings.trace.plumbing", "true")
    },

    plumbDyn := Def.taskDyn {
      Thread.sleep(150)
      Def.task { Thread.sleep(50) }
    }.value,
    runPlumb := { plumbDyn.value },

    verifyFlagOff := {
      val log = streams.value.log
      val traceFile = loadTrace(log, "verifyFlagOff")
      val expectedFile = if (sbtVersion.value.startsWith("1.")) "expected-trace.json" else "expected-trace-sbt2.json"
      verifySummary(log, baseDirectory.value, "verifyFlagOff", traceFile, expectedFile, TimingBounds.forSbt(sbtVersion.value))
      failOnDiffs(log, "verifyFlagOff/routing", PlumbingTraceCheck.assertNoPlumbing(traceFile))
    },

    verifyFlagOn := {
      val log = streams.value.log
      val traceFile = loadTrace(log, "verifyFlagOn")
      val expectedFile = if (sbtVersion.value.startsWith("1.")) "expected-trace.json" else "expected-trace-sbt2.json"
      // Same expected file as the flag-off phase: routing must not change WHICH slices exist,
      // their per-key counts, or their durations — only which track they are drawn on.
      val bounds = TimingBounds.forSbt(sbtVersion.value)
      verifySummary(log, baseDirectory.value, "verifyFlagOn", traceFile, expectedFile, bounds)
      failOnDiffs(log, "verifyFlagOn/routing", PlumbingTraceCheck.assertPlumbingRouting(
        traceFile,
        scopedKey = "root / plumbDyn",
        requiredMainDurationsMs = Seq(50.0, 150.0),
        bounds = bounds
      ))
      // The launcher must carry the auto-expand startup command for the "sbt tasks" group.
      val htmlFile = new java.io.File(sys.props("sbt.task.timings.last.trace.html"))
      val html = {
        val src = scala.io.Source.fromFile(htmlFile)(scala.io.Codec.UTF8)
        try src.mkString
        finally src.close()
      }
      val launcherDiffs =
        (if (!html.contains("dev.perfetto.ExpandTracksByRegex")) Seq("launcher HTML lacks the ExpandTracksByRegex startup command") else Nil) ++
          (if (html.contains("__STARTUP_COMMANDS__")) Seq("launcher HTML has an unresolved __STARTUP_COMMANDS__ placeholder") else Nil)
      failOnDiffs(log, "verifyFlagOn/launcher", launcherDiffs)
    }
  )
