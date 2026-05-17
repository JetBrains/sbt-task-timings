ThisBuild / scalaVersion := "2.12.20"

// Task key declarations
val slowTask      = taskKey[Unit]("A slow task used across multiple scopes")
val mediumTask    = taskKey[Unit]("A medium-duration task")
val fastTask      = taskKey[Unit]("A fast task scoped under slowTask")
val runAll        = taskKey[Unit]("Top-level task that triggers the full graph")
val verifyTimings = taskKey[Unit]("Verify the timing report against expected durations")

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
    // Two scoped slowTask variants in root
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

      // sbt does not print a bare sys.error message inline (it's deferred to `last`), so always
      // log the reason first — log output is forwarded to the scripted console.
      def fail(msg: String): Unit = {
        log.error(s"[verifyTimings] $msg")
        sys.error(s"[verifyTimings] $msg")
      }

      val propKey = "sbt.profile.last.report"
      if (!sys.props.contains(propKey))
        fail(s"System property '$propKey' is not set. Did you run runAll first?")

      val reportPath = sys.props(propKey)
      val reportFile = new java.io.File(reportPath)
      if (!reportFile.exists()) fail(s"Report file does not exist: $reportPath")

      val report = sbt.profile.plugin.impl.TimingReport.read(reportFile)

      if (report.entries.isEmpty) fail(s"No entries found in timing report: $reportPath")
      log.info(s"[verifyTimings] Parsed ${report.entries.size} entries from plugin report.")

      // Expected: label -> (count, expectedDurationMs, avgMs, minMs, maxMs)
      // Durations reflect Thread.sleep values; tolerance = count * 20ms for duration, 20ms for avg/min/max
      val expected: Map[String, (Int, Long, Long, Long, Long)] = Map(
        "slowtask"   -> (3, 450L, 150L, 100L, 200L),  // 3 scoped keys, each runs once: 200+150+100ms
        "mediumtask" -> (1, 250L, 250L, 250L, 250L),
        "fasttask"   -> (1,  80L,  80L,  80L,  80L),
        "runall"     -> (1, 300L, 300L, 300L, 300L)
      )

      val errors = scala.collection.mutable.ListBuffer.empty[String]

      for ((label, (expCount, expDuration, expAvg, expMin, expMax)) <- expected) {
        report.entries.find(_.name.toLowerCase == label) match {
          case None =>
            errors += s"Label '$label' not found in report."
          case Some(entry) =>
            // Count must match exactly
            if (entry.stat.count != expCount)
              errors += s"'$label': count expected=$expCount actual=${entry.stat.count}"

            val tollerance = 20L
            // Duration must be within tolerance
            val durationTolerance = expCount * tollerance
            val durationDiff = math.abs(entry.stat.duration - expDuration)
            if (durationDiff > durationTolerance)
              errors += s"'$label': duration expected=${expDuration}ms actual=${entry.stat.duration}ms (tolerance=${durationTolerance}ms, diff=${durationDiff}ms)"

            // Avg must be within tolerance
            val avgDiff = math.abs(entry.stat.avg - expAvg)
            if (avgDiff > tollerance)
              errors += s"'$label': avg expected=${expAvg}ms actual=${entry.stat.avg}ms (tolerance=${tollerance}ms, diff=${avgDiff}ms)"

            // Min must be within tolerance
            val minDiff = math.abs(entry.stat.min - expMin)
            if (minDiff > tollerance)
              errors += s"'$label': min expected=${expMin}ms actual=${entry.stat.min}ms (tolerance=${tollerance}ms, diff=${minDiff}ms)"

            // Max must be within tolerance
            val maxDiff = math.abs(entry.stat.max - expMax)
            if (maxDiff > tollerance)
              errors += s"'$label': max expected=${expMax}ms actual=${entry.stat.max}ms (tolerance=${tollerance}ms, diff=${maxDiff}ms)"
        }
      }

      if (errors.nonEmpty) {
        fail(s"FAILED with ${errors.size} error(s): ${errors.mkString("; ")}")
      } else {
        log.info("[verifyTimings] PASSED - all labels, counts, and durations verified.")
      }
    }
  )
