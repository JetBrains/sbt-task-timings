ThisBuild / scalaVersion := "2.12.20"

// Task key declarations
val dynTask      = taskKey[Unit]("A task using Def.taskDyn to create anonymous continuations")
val plainTask    = taskKey[Unit]("A plain task for baseline comparison")
val triggerAll   = taskKey[Unit]("Top-level task that triggers the full graph")
val verifyTimings = taskKey[Unit]("Verify the timing report against expected durations")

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
    // Two scoped dynTask variants in root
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

      // sbt does not print a bare sys.error message inline (it's deferred to `last`), so always
      // log the reason first — log output is forwarded to the scripted console.
      def fail(msg: String): Unit = {
        log.error(s"[verifyTimings] $msg")
        sys.error(s"[verifyTimings] $msg")
      }

      val propKey = "sbt.profile.last.report"
      if (!sys.props.contains(propKey))
        fail(s"System property '$propKey' is not set. Did you run triggerAll first?")

      val reportPath = sys.props(propKey)
      val reportFile = new java.io.File(reportPath)
      if (!reportFile.exists()) fail(s"Report file does not exist: $reportPath")

      val report = sbt.profile.plugin.impl.TimingReport.read(reportFile)

      if (report.entries.isEmpty) fail(s"No entries found in timing report: $reportPath")
      log.info(s"[verifyTimings] Parsed ${report.entries.size} entries from plugin report.")

      // Assertion 1: No <anon-...> entries with non-trivial duration — continuation tasks must be
      // attributed to named parents. Internal sbt anonymous tasks may appear with 0ms and are harmless.
      val anonEntries = report.entries.filter(e => e.name.toLowerCase.startsWith("<anon-") && e.stat.duration > 5)
      if (anonEntries.nonEmpty) {
        fail(s"Found ${anonEntries.size} <anon-...> entries with non-trivial duration: ${anonEntries.map(e => s"${e.name}(${e.stat.duration}ms)").mkString(", ")}. Continuation tasks should be attributed to named parents.")
      }

      // Expected: label -> (count, expectedDurationMs, avgMs, minMs, maxMs)
      // Durations reflect Thread.sleep values; tolerance = count * 20ms for duration, 20ms for avg/min/max
      val expected: Map[String, (Int, Long, Long, Long, Long)] = Map(
        "dyntask"    -> (3, 330L, 110L,  50L, 180L),  // 3 scoped keys: 180+100+50ms
        "plaintask"  -> (2, 200L, 100L,  80L, 120L),  // 2 scoped keys: 120+80ms
        "triggerall" -> (1,  60L,  60L,  60L,  60L)
      )

      val errors = scala.collection.mutable.ListBuffer.empty[String]

      for ((label, (expCount, expDuration, expAvg, expMin, expMax)) <- expected) {
        report.entries.find(_.name.toLowerCase == label) match {
          case None =>
            errors += s"Label '$label' not found in report."
          case Some(entry) =>
            // Assertion 2: Count not inflated — dynTask creates 6 Task objects but count must be exactly 3
            if (entry.stat.count != expCount)
              errors += s"'$label': count expected=$expCount actual=${entry.stat.count}"

            // Assertion 3 & 4: Duration includes continuation time + min/avg/max correct
            val durationTolerance = expCount * 15L
            val durationDiff = math.abs(entry.stat.duration - expDuration)
            if (durationDiff > durationTolerance)
              errors += s"'$label': duration expected=${expDuration}ms actual=${entry.stat.duration}ms (tolerance=${durationTolerance}ms, diff=${durationDiff}ms)"

            val avgDiff = math.abs(entry.stat.avg - expAvg)
            if (avgDiff > 15)
              errors += s"'$label': avg expected=${expAvg}ms actual=${entry.stat.avg}ms (tolerance=20ms, diff=${avgDiff}ms)"

            val minDiff = math.abs(entry.stat.min - expMin)
            if (minDiff > 15)
              errors += s"'$label': min expected=${expMin}ms actual=${entry.stat.min}ms (tolerance=20ms, diff=${minDiff}ms)"

            val maxDiff = math.abs(entry.stat.max - expMax)
            if (maxDiff > 15)
              errors += s"'$label': max expected=${expMax}ms actual=${entry.stat.max}ms (tolerance=20ms, diff=${maxDiff}ms)"
        }
      }

      if (errors.nonEmpty) {
        fail(s"FAILED with ${errors.size} error(s): ${errors.mkString("; ")}")
      } else {
        log.info("[verifyTimings] PASSED - all labels, counts, durations, and anon-attribution verified.")
      }
    }
  )
