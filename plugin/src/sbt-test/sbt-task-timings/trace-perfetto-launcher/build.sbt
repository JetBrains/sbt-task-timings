ThisBuild / scalaVersion := "2.12.20"

val workTask       = taskKey[Unit]("A 150ms task so the trace has at least one slice")
val verifyLauncher = taskKey[Unit]("Verify the Perfetto launcher HTML exists and embeds the trace")

lazy val root = (project in file("."))
  .settings(
    workTask := { Thread.sleep(150) },

    verifyLauncher := {
      val log = streams.value.log
      def fail(msg: String): Unit = {
        log.error(s"[verifyLauncher] $msg")
        sys.error(s"[verifyLauncher] $msg")
      }

      val htmlProp = "sbt.task.timings.last.trace.html"
      val traceProp = "sbt.task.timings.last.trace"
      if (!sys.props.contains(htmlProp)) fail(s"System property '$htmlProp' is not set. Did you run a task first?")
      if (!sys.props.contains(traceProp)) fail(s"System property '$traceProp' is not set. Did you run a task first?")

      val htmlFile = new java.io.File(sys.props(htmlProp))
      val traceFile = new java.io.File(sys.props(traceProp))
      if (!htmlFile.exists()) fail(s"Launcher HTML does not exist: ${htmlFile.getAbsolutePath}")
      if (!traceFile.exists()) fail(s"Trace file does not exist: ${traceFile.getAbsolutePath}")

      val diffs = LauncherCheck.check(htmlFile, traceFile)
      if (diffs.nonEmpty) {
        diffs.foreach(d => log.error(s"[verifyLauncher] $d"))
        fail(s"FAILED with ${diffs.size} diff(s): ${diffs.mkString("; ")}")
      } else {
        log.info("[verifyLauncher] PASSED - launcher HTML embeds the trace and the Perfetto handshake")
      }
    }
  )
