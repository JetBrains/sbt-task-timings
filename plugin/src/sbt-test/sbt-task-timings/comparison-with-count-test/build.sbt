ThisBuild / scalaVersion := "3.8.4"

libraryDependencies ++= Seq(
  "org.scalatest"  %% "scalatest"       % "3.2.19"  % Test,
  "com.github.sbt"  % "junit-interface" % "0.13.3"  % Test
)

val compareWithSbtNativeCount = taskKey[Unit]("Compare plugin report label counts against sbt native output")

lazy val root = (project in file("."))
  .settings(
    name := "comparison-with-count-test",

    compareWithSbtNativeCount := {
      val log = streams.value.log

      // sbt does not print a bare sys.error message inline (it's deferred to `last`), so always
      // log the reason first — log output is forwarded to the scripted console.
      def fail(msg: String): Nothing = {
        log.error(s"[compareWithSbtNativeCount] $msg")
        sys.error(s"[compareWithSbtNativeCount] $msg")
      }

      val propKey = "sbt.task.timings.last.report"
      if (!sys.props.contains(propKey))
        fail(s"System property '$propKey' is not set. Did you run root/test first?")

      val reportPath = sys.props(propKey)
      val reportFile = new java.io.File(reportPath)
      if (!reportFile.exists()) fail(s"Report file does not exist: $reportPath")

      val report = sbt.tasktimings.impl.TimingReport.read(reportFile)

      if (report.entries.isEmpty) fail(s"No entries found in timing report: $reportPath")
      log.info(s"[compareWithSbtNativeCount] Parsed ${report.entries.size} entries from plugin report.")

      // Reference map: lowercase label -> expected count, captured per exact sbt version.
      // Derived from sbt native -Dsbt.task.timings=true output for `root/test`
      // (see project/ExpectedCounts.scala). The <anon-*> entry is excluded.
      val host = sbtVersion.value
      val refMap: Map[String, Int] = ExpectedCounts.byVersion.getOrElse(
        host,
        fail(
          s"""No reference counts captured for sbt $host. Generate them by running
             |`sbt -Dsbt.task.timings=true -Dsbt.task.timings.threshold=-1 root/test` on that
             |sbt version and adding the map to project/ExpectedCounts.scala.""".stripMargin
        )
      )

      // Filter out anonymous entries from plugin report
      val pluginEntries = report.entries.filterNot(_.name.startsWith("<anon-"))
      val pluginMap = pluginEntries.map(e => e.name.toLowerCase -> e).toMap
      val pluginKeys = pluginMap.keySet
      val refKeys = refMap.keySet
      val errors = scala.collection.mutable.ListBuffer.empty[String]

      // Check 1: every non-anonymous plugin entry must exist in refMap
      for (entry <- pluginEntries)
        if (!refKeys.contains(entry.name.toLowerCase))
          errors += s"[check1] '${entry.name}' is in plugin report but NOT in reference map."

      // Check 2: every refMap key must exist in the plugin entries
      for (k <- refKeys)
        if (!pluginKeys.contains(k))
          errors += s"[check2] '$k' is in reference map but NOT in plugin report."

      // Check 3: for matched entries, count must agree
      for (entry <- pluginEntries; expCount <- refMap.get(entry.name.toLowerCase)) {
        if (entry.stat.count != expCount)
          errors += s"[check3] '${entry.name}': count expected=$expCount actual=${entry.stat.count}"
      }

      if (errors.nonEmpty) {
        errors.foreach(e => log.error(s"[compareWithSbtNativeCount] $e"))
        fail(s"FAILED with ${errors.size} error(s): ${errors.mkString("; ")}")
      } else {
        log.info(s"[compareWithSbtNativeCount] PASSED – all ${refMap.size} labels matched with correct counts.")
      }
    }
  )
