package sbt.tasktimings.impl

import sbt.*
import sbt.Def.ScopedKey
import sbt.internal.SysProp
import upickle.default.*

import java.io.PrintWriter
import java.util.concurrent.ConcurrentHashMap
import scala.collection.mutable

/** A scoped key's aggregated timing: its scoped key, display label, and summed duration across all instances. */
private[impl] final case class ScopedKeyAggregate(scopedKey: String, label: String, totalNanos: Long)

/**
 * Base class holding the core logic of the task-timing progress reporter for both sbt 1.x and
 * sbt 2.x: it records per-task timing and, on completion, writes a JSON profiling report/Chrome trace to a temp file.
 *
 * `Node` is the executor's task-node type (`Task[?]` on sbt 1, `TaskId[?]` on sbt 2). Each sbt
 * version supplies a thin adapter that implements the `ExecuteProgress` SPI, forwards its
 * callbacks into the `record*` methods here, and provides the two node-introspection methods.
 *
 * Anonymous tasks are attributed to named parents via [[anonOwners]] / [[calledBy]] chains,
 * matching sbt's own [[sbt.internal.AbstractTaskExecuteProgress]] strategy.
 */
abstract class TaskTimingCore[Node <: AnyRef] {

  /** The task's explicit name, if any. */
  protected def definedName(node: Node): Option[String]

  /** The scoped key the task was derived from (its `taskDefinitionKey` attribute), or `None` for a genuinely anonymous task. */
  protected def definedScopedKey(node: Node): Option[ScopedKey[?]]

  private val timings = new ConcurrentHashMap[Node, Timer]

  /**
   * Maps a dependency to the task that registered it. Populated at graph construction
   * time in `recordRegistered`. Used during name resolution to walk from an anonymous
   * task toward a named parent.
   *
   * Works together with [[calledBy]] to form a resolution chain. For `Def.taskDyn` with
   * `.value`, both maps are needed: `calledBy` links the runtime continuation to the
   * anonymous `FlatMapped` node, and `anonOwners` links that node to the named task.
   */
  private val anonOwners = new ConcurrentHashMap[Node, Node]()

  /**
   * Maps a runtime-spawned continuation to the task that produced it. Populated in
   * `recordStop` when a task returns a continuation (`Left(newTask)`) instead of a value.
   */
  private val calledBy = new ConcurrentHashMap[Node, Node]()

  private val nameResolver = new TaskNameResolver[Node](anonOwners, calledBy, definedName, definedScopedKey)

  @volatile var logger: Option[sbt.util.Logger] = None

  /** Clears all recorded state. */
  protected final def resetState(): Unit = {
    timings.clear()
    anonOwners.clear()
    calledBy.clear()
    nameResolver.clear()
  }

  /** Records anonymous pending dependencies as owned by the task that registered them. */
  protected final def recordRegistered(task: Node, pendingDeps: Iterable[Node]): Unit =
    pendingDeps.foreach { dep =>
      if (definedScopedKey(dep).isEmpty) {
        anonOwners.put(dep, task)
      }
    }

  /** Starts the task's timer on the executing thread. */
  protected final def recordStart(task: Node): Unit = {
    val timer = new Timer
    timings.put(task, timer)
    timer.start()
  }

  /**
   * Stops the task's timer; when the task produced a runtime continuation (`Def.taskDyn`),
   * links it back to this task for name attribution.
   */
  protected final def recordStop(task: Node, continuation: Option[Node]): Unit = {
    // Stamp before the lookup, for the same reason `recordStart` stamps after the insert.
    val endNanos = System.nanoTime()
    Option(timings.get(task)).foreach { timer =>
      timer.stop(endNanos)
    }

    continuation.foreach { t =>
      calledBy.put(t, task)
    }
  }

  /** Writes the trace and timing-report artifacts. */
  protected final def summarize(): Unit =
    printSummary()

  /**
   * Records the timing of one task instance. Constructed in [[recordStart]] on the executor thread
   * that runs the task, so `threadId`/`threadName` identify that thread.
   */
  private class Timer {
    val threadId: Long = Thread.currentThread().getId
    val threadName: String = Thread.currentThread().getName
    @volatile private var startNanos0: Long = 0L
    private var endNanos0: Long = 0L
    @volatile private var stopped0: Boolean = false

    /** Stamps the start. Called by [[recordStart]] once the node is registered in `timings`. */
    def start(): Unit = startNanos0 = System.nanoTime()

    /** Stamps the end with a clock reading taken before the `timings` lookup. */
    def stop(at: Long): Unit = {
      endNanos0 = at
      stopped0 = true
    }

    def stopped: Boolean = stopped0
    def startNanos: Long = startNanos0
    def endNanos: Long = endNanos0
    def durationNanos: Long = endNanos0 - startNanos0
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
   * Fold every stopped instance's duration into its owning scoped key. Multiple task nodes can map
   * to the same scoped key (anonymous sub-tasks attributed to a named parent via [[anonOwners]]/[[calledBy]]), so we sum them.
   */
  private def scopedKeyAggregates: Seq[ScopedKeyAggregate] = {
    val instances = Vector.newBuilder[(String, String, Long)]
    timings.forEach { (task, timing) =>
      if (timing.stopped) {
        val names = nameResolver.resolveNames(task)
        instances += ((names.scopedKey, names.label, timing.durationNanos))
      }
    }

    // Group instances by scoped key.
    val instancesByKey = instances.result().groupBy { case (scopedKey, _, _) => scopedKey }

    // Sum durations per key
    instancesByKey.map { case (scopedKey, rows) =>
      ScopedKeyAggregate(scopedKey, label = rows.head._2, totalNanos = rows.map(_._3).sum)
    }.toVector
  }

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

    slices.toSeq
  }

  /**
   * Write `content` to a file and expose its path via system property when [[isUnderScriptedTest]].
   * The log line uses a `file:///...` URI rather than a bare path, so terminals that auto-detect
   * `file://` links can make it clickable.
   */
  private def writeArtifact(content: String, artifact: TimingArtifact): File = {
    val outFile = new File(
      System.getProperty("java.io.tmpdir"),
      s"sbt-task-timings-${artifact.baseName}-${System.currentTimeMillis()}.${artifact.extension}")
    val pw = new PrintWriter(outFile, "UTF-8")
    try {
      pw.print(content)
    } finally {
      pw.close()
    }

    if (isUnderScriptedTest) {
      System.setProperty(artifact.scriptedPropKey, outFile.getAbsolutePath)
    }
    logger.foreach(_.info(s"[sbt-task-timings] ${artifact.logLabel} ${outFile.toPath.toUri}"))
    outFile
  }

  /** Whether it's under a scripted test. */
  private def isUnderScriptedTest: Boolean =
    System.getProperty("sbt.scripted", "false") == "true"

  private def isTraceEnabled: Boolean =
    System.getProperty("sbt.task.timings.trace", "true").toBoolean

  private def isTraceHtmlEnabled: Boolean =
    System.getProperty("sbt.task.timings.trace.html", "true").toBoolean

  private def isPlumbingTrackEnabled: Boolean =
    System.getProperty("sbt.task.timings.trace.plumbing", "true").toBoolean

  private def printSummary(): Unit = {
    val threshold = SysProp.taskTimingsThreshold
    val (unit, divider) = SysProp.taskTimingsUnit

    val aggregates = scopedKeyAggregates

    // Write trace file
    if (isTraceEnabled) {
      val rawSlices = collectSlices(aggregates, threshold, divider)
      val slices = if (isPlumbingTrackEnabled) PlumbingClassifier.classify(rawSlices) else rawSlices
      if (slices.nonEmpty) {
        val trace = ChromeTrace.build(slices)
        val traceFile = writeArtifact(write(trace, indent = 2), TimingArtifact.Trace)
        if (isTraceHtmlEnabled) {
          val html = PerfettoLauncher.render(
            compactTraceJson = write(trace),
            traceFileName = traceFile.getName,
            traceFilePath = traceFile.getAbsolutePath,
            hasPlumbing = slices.exists(_.isPlumbing))
          writeArtifact(html, TimingArtifact.TraceLauncher)
        }
      }
    }

    val data = timingsByName(aggregates, threshold, divider)
    // Write timing report
    if (data.nonEmpty) {
      val sortedData = data.toSeq.sortBy { case (_, stat) => -stat.duration }
      val report = TimingReport(label = "Task Timing Summary", threshold, unit, sortedData.map { case (n, s) => TimingEntry(n, s) })
      writeArtifact(write(report, indent = 2), TimingArtifact.Report)
    }
  }
}
