package sbt.profile.plugin.impl

import sbt.*
import sbt.internal.SysProp
import sbt.internal.util.RMap
import upickle.default.*

import java.util.concurrent.ConcurrentHashMap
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

  private class Timer {
    private val startNanos: Long = System.nanoTime()
    private var endNanos: Long = 0L

    def stop(): Unit = endNanos = System.nanoTime()

    def durationNanos: Long = endNanos - startNanos
  }

  /**
   * Convert a nanosecond duration into the configured unit. Replicates
   * sbt's own [[sbt.internal.TaskTimings]] `divide` method. The divider comes from
   * [[sbt.internal.SysProp.taskTimingsUnit]]: ns=0, µs=3, ms=6, s=9.
   */
  private def divide(nanos: Long, divider: Int): Long =
    (0 until divider).foldLeft(nanos)((acc, _) => acc / 10L)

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

  private def timingsByName(threshold: Long, divider: Int): mutable.Map[String, Stat] = {
    // scoped key (e.g. "root / Compile / compile") -> total duration in nanoseconds
    val durationByKey = mutable.Map.empty[String, Long]
    // scoped key -> display label (e.g. "compile"), first-seen wins
    val labelByKey = mutable.Map.empty[String, String]

    // Pass 1: fold all task durations into their owning scoped key.
    // Multiple Task objects can map to the same scoped key (anonymous sub-tasks
    // attributed to a named parent via anonOwners/calledBy), so we sum them.
    timings.forEach { (task, timing) =>
      val duration = timing.durationNanos
      val names = nameResolver.resolveNames(task)
      durationByKey(names.scopedKey) = durationByKey.getOrElse(names.scopedKey, 0L) + duration
      labelByKey.getOrElseUpdate(names.scopedKey, names.label)
    }

    // Pass 2: aggregate per label across scoped keys and filter above threshold
    val result = mutable.Map.empty[String, Stat]

    durationByKey
      .map { case (scopedKey, nanos) => scopedKey -> divide(nanos, divider) }
      .filter { case (_, duration) => duration > threshold }
      .foreach { case (scopedKey, keyDuration) =>
        val label = labelByKey(scopedKey)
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

    result
  }

  private def printSummary(): Unit = {
    val threshold = SysProp.taskTimingsThreshold
    val (unit, divider) = SysProp.taskTimingsUnit

    val data = timingsByName(threshold, divider)
    if (data.isEmpty) {
      logger.foreach(_.info(
        s"[sbt-profile] No timing entries to report: all tasks were at or below the threshold of $threshold $unit."))
      return
    }

    val label = "Task Timing Summary"
    val sortedData = data.toSeq.sortBy { case (_, stat) => -stat.duration }

    val outFile = new java.io.File(System.getProperty("java.io.tmpdir"), s"sbt-profile-${System.currentTimeMillis()}.json")
    val pw = new java.io.PrintWriter(outFile)
    try {
      val report = TimingReport(label, threshold, unit, sortedData.map { case (n, s) => TimingEntry(n, s) })
      pw.print(write(report, indent = 2))
    } finally {
      pw.close()
    }
    // Only expose the report path via a system property under scripted tests, which
    // read it to locate the generated report.
    if (System.getProperty("sbt.scripted", "false") == "true") {
      System.setProperty("sbt.profile.last.report", outFile.getAbsolutePath)
    }
    logger.foreach(_.info(s"[sbt-profile] Timing report written to ${outFile.getAbsolutePath}"))
  }
}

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
