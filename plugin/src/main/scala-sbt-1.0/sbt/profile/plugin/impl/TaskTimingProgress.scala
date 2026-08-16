package sbt.profile.plugin.impl

import sbt.*
import sbt.internal.SysProp
import sbt.internal.util.RMap
import upickle.default.*

import java.io.PrintWriter
import java.util.concurrent.ConcurrentHashMap
import scala.collection.JavaConverters.*
import scala.collection.mutable
import scala.io.Source
import scala.util.Using

/**
 * An [[ExecuteProgress]] that records per-task timing and writes a JSON
 * profiling report to a temp file on completion.
 *
 * Anonymous tasks are attributed to named parents via [[anonOwners]] / [[calledBy]] chains,
 * matching sbt's own [[sbt.internal.AbstractTaskExecuteProgress]] strategy.
 */
class TaskTimingProgress extends ExecuteProgress[Task] {

  private val timings = new ConcurrentHashMap[Task[_], Timer]
  /**
   * Maps a dependency to the task that registered it. Populated at graph construction
   * time in `afterRegistered`. Used during name resolution to walk from an anonymous
   * task toward a named parent.
   *
   * Works together with [[calledBy]] to form a resolution chain. For `Def.taskDyn` with
   * `.value`, both maps are needed: `calledBy` links the runtime continuation to the
   * anonymous `FlatMapped` node, and `anonOwners` links that node to the named task.
   */
  private val anonOwners = new ConcurrentHashMap[Task[_], Task[_]]()
  /**
   * Maps a runtime-spawned continuation to the task that produced it. Populated in
   * `afterWork` when a task returns `Left(newTask)` instead of a value.
   * This only happens with `Def.taskDyn`, where the chosen branch is a brand-new `Task` that didn't exist during graph construction.
   */
  private val calledBy = new ConcurrentHashMap[Task[_], Task[_]]()

  private val nameResolver = new TaskNameResolver(anonOwners, calledBy)

  @volatile var logger: Option[sbt.util.Logger] = None

  override def initial(): Unit = {
    timings.clear()
    anonOwners.clear()
    calledBy.clear()
    nameResolver.clear()
  }

  override def afterRegistered(
      task: Task[_],
      allDeps: Iterable[Task[_]],
      pendingDeps: Iterable[Task[_]]
  ): Unit =
    pendingDeps.foreach { dep =>
      if (TaskName.transformNode(dep).isEmpty) {
        anonOwners.put(dep, task)
      }
    }

  override def afterReady(task: Task[_]): Unit = ()

  /**
   * Records the timing of one task instance. Constructed in [[beforeWork]] on the executor thread
   * that runs the task, so `threadId`/`threadName` identify that thread.
   */
  private class Timer {
    val startNanos: Long = System.nanoTime()
    val threadId: Long = Thread.currentThread().getId
    val threadName: String = Thread.currentThread().getName
    private var endNanos0: Long = 0L
    private var stopped0: Boolean = false

    def stop(): Unit = {
      endNanos0 = System.nanoTime()
      stopped0 = true
    }

    def stopped: Boolean = stopped0
    def endNanos: Long = endNanos0
    def durationNanos: Long = endNanos0 - startNanos
  }

  /**
   * Convert a nanosecond duration into the configured unit. Replicates
   * sbt's own [[sbt.internal.TaskTimings]] `divide` method. The divider comes from
   * [[sbt.internal.SysProp.taskTimingsUnit]]: ns=0, µs=3, ms=6, s=9.
   */
  private def divide(nanos: Long, divider: Int): Long =
    (0 until divider).foldLeft(nanos)((acc, _) => acc / 10L)

  /** Whether `nanos`, converted to the configured unit is above the threshold. */
  private def aboveThreshold(nanos: Long, threshold: Long, divider: Int): Boolean =
    divide(nanos, divider) > threshold

  /**
   * Fold every stopped instance's duration into its owning scoped key. Multiple Task objects can map
   * to the same scoped key (anonymous sub-tasks attributed to a named parent via [[anonOwners]]/[[calledBy]]), so we sum them.
   */
  private def scopedKeyAggregates: Seq[ScopedKeyAggregate] = {
    val instances = timings.asScala.iterator.collect { case (task, timing) if timing.stopped =>
      val names = nameResolver.resolveNames(task)
      (names.scopedKey, names.label, timing.durationNanos)
    }.toVector

    // Group instances by scoped key.
    val instancesByKey = instances.groupBy { case (scopedKey, _, _) => scopedKey }

    // Sum durations per key
    instancesByKey.map { case (scopedKey, rows) =>
      ScopedKeyAggregate(scopedKey, label = rows.head._2, totalNanos = rows.map(_._3).sum)
    }.toVector
  }

  override def beforeWork(task: Task[_]): Unit = {
    timings.put(task, new Timer)
    ()
  }

  override def afterWork[A](task: Task[A], result: Either[Task[A], Result[A]]): Unit = {
    Option(timings.get(task)).foreach { timer =>
      timer.stop()
    }

    result.left.foreach { t =>
      calledBy.put(t, task)
    }
  }

  override def afterCompleted[A](task: Task[A], result: Result[A]): Unit = ()

  override def afterAllCompleted(results: RMap[Task, Result]): Unit =
    printSummary()

  override def stop(): Unit = ()

  private def timingsByName(aggregates: Seq[ScopedKeyAggregate], threshold: Long, divider: Int): Map[String, Stat] = {
    // Aggregate per label across scoped keys and filter above threshold
    val result = mutable.Map.empty[String, Stat]

    aggregates
      .filter(a => aboveThreshold(a.totalNanos, threshold, divider))
      .foreach { a =>
        val keyDuration = divide(a.totalNanos, divider)
        val label = a.label
        val prev = result.getOrElse(label, Stat(0, 0L, 0L, Long.MaxValue, Long.MinValue))
        val newCount = prev.count + 1
        val newDuration = prev.duration + keyDuration

        result(label) = Stat(
          newCount,
          newDuration,
          newDuration / newCount,
          math.min(prev.min, keyDuration),
          math.max(prev.max, keyDuration)
        )
      }

    result.toMap
  }

  /**
   * Select slices for the Chrome trace event file. An sbt scoped key is included when its summed duration is above
   * the threshold — the same rule [[timingsByName]] uses — so the trace and the report always agree on which keys appear.
   *
   * Caveat (!): once a scoped key is included, ALL of its instances are emitted as slices, even
   * sub-threshold ones. The aggregate report collapses a scoped key into a single row (summing every
   * instance, including the anonymous sub-tasks attributed to it via [[anonOwners]]/[[calledBy]]),
   * whereas the trace keeps those instances separate — so one scoped key can appear as several slices.
   */
  private def collectSlices(aggregates: Seq[ScopedKeyAggregate], threshold: Long, divider: Int): Seq[TraceSlice] = {
    val qualifying = aggregates
      .collect { case a if aboveThreshold(a.totalNanos, threshold, divider) => a.scopedKey }
      .toSet

    val slices = mutable.ArrayBuffer.empty[TraceSlice]
    timings.forEach { (task, timer) =>
      if (timer.stopped) {
        val names = nameResolver.resolveNames(task)
        if (qualifying.contains(names.scopedKey)) {
          slices += TraceSlice(
            name = names.label,
            scopedKey = names.scopedKey,
            tid = timer.threadId,
            threadName = timer.threadName,
            startNanos = timer.startNanos,
            endNanos = timer.endNanos
          )
        }
      }
    }

    slices
  }

  /**
   * Write `content` to a file under the temp dir
   * and expose its path via system property when [[isUnderScriptedTest]].
   */
  private def writeArtifact(content: String, artifact: Artifact): Unit = {
    val outFile = new File(
      System.getProperty("java.io.tmpdir"),
      s"sbt-profile-${artifact.baseName}-${System.currentTimeMillis()}.json")
    val pw = new PrintWriter(outFile)
    try {
      pw.print(content)
    } finally {
      pw.close()
    }

    if (isUnderScriptedTest) {
      System.setProperty(artifact.scriptedPropKey, outFile.getAbsolutePath)
    }
    logger.foreach(_.info(s"[sbt-profile] ${artifact.logNoun} written to ${outFile.getAbsolutePath}"))
  }

  /**
   * Whether we're running under a scripted test. The report/trace file paths are exposed via system
   * properties only in that case, so tests can locate them.
   */
  private def isUnderScriptedTest: Boolean =
    System.getProperty("sbt.scripted", "false") == "true"

  /** Whether the Chrome trace file should be written. Disable with `-Dsbt.profile.trace=false`. */
  private def isTraceEnabled: Boolean =
    System.getProperty("sbt.profile.trace", "true").toBoolean

  private def printSummary(): Unit = {
    val threshold = SysProp.taskTimingsThreshold
    val (unit, divider) = SysProp.taskTimingsUnit

    val aggregates = scopedKeyAggregates

    // Write trace file
    if (isTraceEnabled) {
      val slices = collectSlices(aggregates, threshold, divider)
      if (slices.isEmpty) {
        logger.foreach(_.info(
          s"[sbt-profile] No trace entries to write: all tasks were at or below the threshold of $threshold $unit."))
      } else {
        val trace = ChromeTrace.build(slices)
        writeArtifact(write(trace, indent = 2), Artifact.Trace)
      }
    }

    val data = timingsByName(aggregates, threshold, divider)
    if (data.isEmpty) {
      logger.foreach(_.info(
        s"[sbt-profile] No timing entries to report: all tasks were at or below the threshold of $threshold $unit."))
      return
    }

    // Write timing report
    val sortedData = data.toSeq.sortBy { case (_, stat) => -stat.duration }
    val report = TimingReport(label = "Task Timing Summary", threshold, unit, sortedData.map { case (n, s) => TimingEntry(n, s) })
    writeArtifact(write(report, indent = 2), Artifact.Report)
  }
}

/**
 * A profiling output file kind. Single source of truth for each artifact's filename base, the noun
 * used in the log line, and the system property that exposes its path under scripted tests.
 */
sealed abstract class Artifact(val baseName: String, val logNoun: String, val scriptedPropKey: String)
object Artifact {
  case object Trace  extends Artifact("trace", "Trace", "sbt.profile.last.trace")
  case object Report extends Artifact("report", "Timing report", "sbt.profile.last.report")
}

/** A scoped key's aggregated timing: its scoped key, display label, and summed duration across all instances. */
final case class ScopedKeyAggregate(scopedKey: String, label: String, totalNanos: Long)

/** Aggregated timing statistics. All time fields are in the configured unit (milliseconds by default). */
case class Stat(count: Int, duration: Long, avg: Long, min: Long, max: Long)
object Stat {
  implicit val rw: ReadWriter[Stat] = macroRW
}

case class TimingEntry(name: String, stat: Stat)
object TimingEntry {
  implicit val rw: ReadWriter[TimingEntry] = macroRW
}

/**
 * @param threshold the duration threshold entries were filtered against, in `unit`
 * @param unit      the time unit all durations in this report are expressed in (e.g. "ms", "sec")
 */
case class TimingReport(label: String, threshold: Long, unit: String, entries: Seq[TimingEntry])
object TimingReport {
  implicit val rw: ReadWriter[TimingReport] = macroRW

  def read(file: java.io.File): TimingReport =
    Using(Source.fromFile(file)(scala.io.Codec.UTF8)) { source =>
      upickle.default.read[TimingReport](source.mkString)
    } match {
      case scala.util.Success(report) => report
      case scala.util.Failure(e) =>
        throw new IllegalArgumentException(s"Failed to read timing report from: $file", e)
    }
}
