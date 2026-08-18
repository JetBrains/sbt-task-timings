package sbt.profile.plugin.impl

import org.scalatest.funsuite.AnyFunSuite

/** Unit test for [[ChromeTrace.build]]. */
class ChromeTraceSpec extends AnyFunSuite {

  private val Millis = 1000000L // nanos per millisecond

  private def sliceEvents(trace: ujson.Value): Seq[ujson.Value] =
    trace("traceEvents").arr.filter(_("ph").str == "X").toSeq

  private def metaEvents(trace: ujson.Value): Seq[ujson.Value] =
    trace("traceEvents").arr.filter(_("ph").str == "M").toSeq

  // Tasks are timed with a clock that doesn't start at 0. The trace should instead start at the
  // first task (ts=0) and keep later tasks at their real gap (here 5ms).
  test("timestamps are normalized (earliest at ts=0) and durations are in microseconds") {
    val base = 1000L * Millis // arbitrary absolute t0
    val slices = Seq(
      TraceSlice("first", "root / first", tid = 1L, threadName = "exec-1",
        startNanos = base, endNanos = base + 2 * Millis),
      TraceSlice("second", "root / second", tid = 1L, threadName = "exec-1",
        startNanos = base + 5 * Millis, endNanos = base + 6 * Millis)
    )

    val events = sliceEvents(ChromeTrace.build(slices))
    val byName = events.map(e => e("name").str -> e).toMap

    assert(byName("first")("ts").num == 0.0)      // earliest slice → t=0 (t0 = min startNanos)
    assert(byName("second")("ts").num == 5000.0)  // 5ms later → 5000µs
    assert(byName("first")("dur").num == 2000.0)  // 2ms duration → 2000µs
  }

  test("one thread_name metadata event per distinct tid, carrying the thread name") {
    val base = 0L
    val slices = Seq(
      // two slices share tid=1 → still only ONE metadata event for tid 1
      TraceSlice("a", "root / a", tid = 1L, threadName = "exec-1",
        startNanos = base, endNanos = base + Millis),
      TraceSlice("b", "root / b", tid = 1L, threadName = "exec-1",
        startNanos = base + Millis, endNanos = base + 2 * Millis),
      TraceSlice("c", "root / c", tid = 2L, threadName = "exec-2",
        startNanos = base, endNanos = base + Millis)
    )

    val metas = metaEvents(ChromeTrace.build(slices))
    assert(metas.forall(_("name").str == "thread_name"))
    // exactly one per distinct tid (1 and 2), not one per slice
    val byTid = metas.map(m => m("tid").num.toLong -> m("args")("name").str).toMap
    assert(byTid.size == 2)
    assert(byTid(1L) == "exec-1")
    assert(byTid(2L) == "exec-2")
  }

  test("each slice carries its name and its scopedKey in args") {
    val slices = Seq(
      TraceSlice("compile", "root / Compile / compile", tid = 7L, threadName = "exec-7",
        startNanos = 0L, endNanos = Millis)
    )

    val e = sliceEvents(ChromeTrace.build(slices)).head
    assert(e("name").str == "compile")
    assert(e("args")("scopedKey").str == "root / Compile / compile")
  }

  test("empty input yields an empty traceEvents array and does not throw") {
    val trace = ChromeTrace.build(Nil)
    assert(trace("displayTimeUnit").str == "ms")
    assert(trace("traceEvents").arr.isEmpty)
  }
}
