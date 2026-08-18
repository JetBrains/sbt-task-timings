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
 */
case class TraceSlice(
    name: String,
    scopedKey: String,
    tid: Long,
    threadName: String,
    startNanos: Long,
    endNanos: Long
)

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
    args: Map[String, String]
)
object MetadataEvent {
  implicit val rw: ReadWriter[MetadataEvent] = macroRW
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

  /** Every event shares one process id — a build is a single OS process. */
  private val Pid = 0

  private def toMicros(nanos: Long): Double = nanos / 1000.0

  /**
   * Build a Chrome Trace document from the given task instances.
   *
   * Each slice becomes one `ph:X` event, plus one `ph:M` `thread_name` event per distinct `tid`
   * so tracks show a name. Times are shifted so the earliest slice starts at 0 and converted to
   * microseconds. Empty input gives an empty trace.
   */
  def build(slices: Seq[TraceSlice]): ujson.Value = {
    // Normalize timestamps so the earliest slice starts at t=0.
    val t0 = if (slices.isEmpty) 0L else slices.map(_.startNanos).min

    val completeEvents: Seq[CompleteEvent] = slices.map { s =>
      CompleteEvent(
        name = s.name,
        cat = "task",
        ph = "X",
        ts = toMicros(s.startNanos - t0),
        dur = toMicros(s.endNanos - s.startNanos),
        pid = Pid,
        tid = s.tid,
        args = Map("scopedKey" -> s.scopedKey)
      )
    }

    val metadataEvents: Seq[MetadataEvent] = slices
      .map(s => s.tid -> s.threadName)
      .distinct
      .map { case (tid, threadName) =>
        MetadataEvent(
          name = "thread_name",
          ph = "M",
          pid = Pid,
          tid = tid,
          args = Map("name" -> threadName)
        )
      }

    ujson.Obj(
      "displayTimeUnit" -> "ms",
      "traceEvents" -> ujson.Arr.from(completeEvents.map(writeJs(_)) ++ metadataEvents.map(writeJs(_)))
    )
  }
}
