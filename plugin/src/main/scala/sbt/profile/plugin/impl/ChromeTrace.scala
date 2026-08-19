package sbt.profile.plugin.impl

import upickle.default.*

/**
 * A single timed task instance, ready to be rendered as one slice on the timeline.
 *
 * @param name       short display label (e.g. `compile`)
 * @param scopedKey  fully qualified key (e.g. `root / Compile / compile`), shown in slice args
 * @param tid        executor thread id the task ran on (becomes the Perfetto track)
 * @param threadName executor thread name, used for the track label
 * @param startNanos absolute start time from `System.nanoTime()`
 * @param endNanos   absolute end time from `System.nanoTime()`
 * @param isPlumbing whether this instance was classified as plumbing (see [[PlumbingClassifier]]);
 *                   plumbing slices are drawn on a synthetic `"<thread> (plumbing)"` track
 */
case class TraceSlice(
    name: String,
    scopedKey: String,
    tid: Long,
    threadName: String,
    startNanos: Long,
    endNanos: Long,
    isPlumbing: Boolean = false
) {
  def durationNanos: Long = endNanos - startNanos
}

/** A complete-event (`ph:X`) slice — one timed task instance on the timeline. */
case class CompleteEvent(
    name: String,
    cat: String,
    ph: String,
    ts: Double,
    dur: Double,
    pid: Int,
    tid: Long,
    args: Map[String, String]
)
object CompleteEvent {
  implicit val rw: ReadWriter[CompleteEvent] = macroRW
}

/**
 * A metadata (`ph:M`) event — here, `thread_name`, which labels a track with its thread name.
 *
 * Slices ([[CompleteEvent]]) carry only a numeric `tid`, so the viewer groups them into one track per
 * thread but has no name for it. A `thread_name` metadata event supplies that label, so
 * the track reads as e.g. `sbt-executor-3` instead of a bare id.
 */
case class MetadataEvent(
    name: String,
    ph: String,
    pid: Int,
    tid: Long,
    args: ujson.Value
)
object MetadataEvent {
  implicit val rw: ReadWriter[MetadataEvent] = macroRW
}

/**
 * A process-level metadata (`ph:M`) event: `process_name` labels a process group, and
 * `process_sort_index` orders the groups in the viewer (lower first).
 */
case class ProcessMetadataEvent(
    name: String,
    ph: String,
    pid: Int,
    args: ujson.Value
)
object ProcessMetadataEvent {
  implicit val rw: ReadWriter[ProcessMetadataEvent] = macroRW
}

/**
 * Builds a Chrome Trace Event Format document from timed task instances.
 *
 * Events are modeled as upickle case classes ([[CompleteEvent]] / [[MetadataEvent]]) and serialized with `writeJs`.
 * They are intentionally NOT unified under a sealed trait: upickle would then stamp a `"$type"` discriminator
 * onto each element, which is not part of the flat Chrome schema. Keeping them as standalone types and
 * assembling the heterogeneous `traceEvents` array from `writeJs(event)` yields clean objects.
 */
object ChromeTrace {

  /** Main slices share one process id — a build is a single OS process. */
  private val Pid = 0

  /**
   * Synthetic process id for plumbing slices. Putting them in their own process group makes the
   * viewer render ALL plumbing as one distinct, collapsible block after the build's own group
   * (pid order plus an explicit `process_sort_index` push it to the bottom). Perfetto collapses
   * multi-process traces by default, so the Perfetto launcher auto-expands the main group via a
   * `startupCommands` deep-link (see [[PerfettoLauncher]]).
   */
  private[impl] val PlumbingPid = 1

  /** The main process group's name. */
  private[impl] val MainProcessName = "sbt tasks"

  /** The plumbing process group's name — collapsed by default. */
  private[impl] val PlumbingProcessName = "sbt plumbing"

  /**
   * Offset added to a real thread id to derive its plumbing track's tid — far above any real Java
   * thread id, so each thread gets its own collision-free plumbing track. Must stay below 2&#94;32:
   * Perfetto stores tids as 32-bit values and mangles anything larger to 0, merging all plumbing
   * onto one bogus "main thread" track.
   */
  private[impl] val PlumbingTidOffset: Long = 1L << 20

  private def syntheticTid(tid: Long): Long = tid + PlumbingTidOffset

  /** The track a slice is drawn on: its real thread, or the thread's synthetic plumbing track. */
  private def renderedTid(s: TraceSlice): Long =
    if (s.isPlumbing) syntheticTid(s.tid) else s.tid

  /** The process group a slice is drawn in: the build's own, or the bottom plumbing group. */
  private def renderedPid(s: TraceSlice): Int =
    if (s.isPlumbing) PlumbingPid else Pid

  /** The label of the track a slice is drawn on; the suffix keeps plumbing tracks self-describing. */
  private def renderedThreadName(s: TraceSlice): String =
    if (s.isPlumbing) s.threadName + " (plumbing)" else s.threadName

  private def toMicros(nanos: Long): Double = nanos / 1000.0

  /**
   * Build a Chrome Trace document from the given task instances.
   *
   * Each slice becomes one `ph:X` event, plus one `ph:M` `thread_name` event per distinct rendered
   * `(pid, tid)` so tracks show a name. Slices marked [[TraceSlice.isPlumbing]] are drawn in a
   * separate `"sbt plumbing"` process group on a synthetic per-thread `"<thread> (plumbing)"` track; everything else
   * keeps its real thread in the `"sbt tasks"` group with.Times are shifted so the earliest slice starts at 0
   * and converted to microseconds. Empty input gives an empty trace.
   */
  def build(slices: Seq[TraceSlice]): ujson.Value = {
    // Normalize timestamps so the earliest slice starts at t=0.
    val t0 = if (slices.isEmpty) 0L else slices.map(_.startNanos).min

    // Emit main slices before plumbing ones: viewers that fall back to encounter order for process
    // grouping then still show the build's own group first. A no-op when nothing is plumbing.
    val (plumbingSlices, mainSlices) = slices.partition(_.isPlumbing)
    val ordered = mainSlices ++ plumbingSlices

    val completeEvents: Seq[CompleteEvent] = ordered.map { s =>
      CompleteEvent(
        name = s.name,
        cat = if (s.isPlumbing) "plumbing" else "task",
        ph = "X",
        ts = toMicros(s.startNanos - t0),
        dur = toMicros(s.endNanos - s.startNanos),
        pid = renderedPid(s),
        tid = renderedTid(s),
        args = Map("scopedKey" -> s.scopedKey)
      )
    }

    val threadNameEvents: Seq[MetadataEvent] = ordered
      .map(s => (renderedPid(s), renderedTid(s), renderedThreadName(s)))
      .distinct
      .map { case (pid, tid, threadName) =>
        MetadataEvent(
          name = "thread_name",
          ph = "M",
          pid = pid,
          tid = tid,
          args = ujson.Obj("name" -> threadName)
        )
      }

    // Name and order the two process groups — only once the plumbing group actually exists.
    val processEvents: Seq[ProcessMetadataEvent] =
      if (plumbingSlices.isEmpty) Nil
      else
        Seq(
          ProcessMetadataEvent("process_name", "M", Pid, ujson.Obj("name" -> MainProcessName)),
          ProcessMetadataEvent("process_name", "M", PlumbingPid, ujson.Obj("name" -> PlumbingProcessName)),
          ProcessMetadataEvent("process_sort_index", "M", Pid, ujson.Obj("sort_index" -> 0)),
          ProcessMetadataEvent("process_sort_index", "M", PlumbingPid, ujson.Obj("sort_index" -> 1))
        )

    ujson.Obj(
      "displayTimeUnit" -> "ms",
      "traceEvents" -> ujson.Arr.from(
        completeEvents.map(writeJs(_)) ++ threadNameEvents.map(writeJs(_)) ++ processEvents.map(writeJs(_)))
    )
  }
}
