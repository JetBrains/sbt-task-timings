package sbt.profile.plugin.impl

import org.scalatest.funsuite.AnyFunSuite

/** Unit test for [[PlumbingClassifier.classify]]. */
class PlumbingClassifierSpec extends AnyFunSuite {

  private val Millis = 1000000L // nanos per millisecond

  private def slice(
      scopedKey: String,
      durationNanos: Long,
      startNanos: Long = 0L,
      tid: Long = 1L,
      name: String = "task"
  ): TraceSlice =
    TraceSlice(name, scopedKey, tid, threadName = s"exec-$tid",
      startNanos = startNanos, endNanos = startNanos + durationNanos)

  private def mains(slices: Seq[TraceSlice]): Seq[TraceSlice] = slices.filterNot(_.isPlumbing)
  private def plumbing(slices: Seq[TraceSlice]): Seq[TraceSlice] = slices.filter(_.isPlumbing)

  test("core rule: slice is \"plumbing\" if below 10% share and below 1ms") {
    // share boundary: total = 800000ns, small slice = 80000ns → exactly 10% → main
    val atShare = PlumbingClassifier.classify(Seq(
      slice("root / k", durationNanos = 80000L),
      slice("root / k", durationNanos = 720000L, startNanos = Millis)
    ))
    assert(atShare.forall(!_.isPlumbing))

    // just below 10% share (and below 1ms) → plumbing
    val belowShare = PlumbingClassifier.classify(Seq(
      slice("root / k", durationNanos = 79999L),
      slice("root / k", durationNanos = 720001L, startNanos = Millis)
    ))
    assert(plumbing(belowShare).map(_.durationNanos) == Seq(79999L))

    // absolute cap: sub-10%-share instance at exactly 1ms → main; at 1ms - 1ns → plumbing
    val big = slice("root / k", durationNanos = 100 * Millis, startNanos = 10 * Millis)
    val atCap = PlumbingClassifier.classify(Seq(slice("root / k", durationNanos = Millis), big))
    assert(atCap.forall(!_.isPlumbing))
    val belowCap = PlumbingClassifier.classify(Seq(slice("root / k", durationNanos = Millis - 1), big))
    assert(plumbing(belowCap).map(_.durationNanos) == Seq(Millis - 1))
  }

  test("dust-only key: exactly one instance is promoted to main as the key's representative") {
    // 30 instances of 100000ns: each share 1/30 < 5%, each < 1ms → all would be demoted
    val dust = (0 until 30).map(i => slice("root / dust", durationNanos = 100000L, startNanos = i * Millis))
    val classified = PlumbingClassifier.classify(dust)
    assert(mains(classified).size == 1)
    assert(plumbing(classified).size == 29)
  }

  test("keys are classified independently: a tiny slice that is 100% of its own key stays main") {
    val classified = PlumbingClassifier.classify(Seq(
      slice("root / big", durationNanos = 100 * Millis),
      slice("root / big", durationNanos = 500L, startNanos = 100 * Millis), // dust of `big`
      slice("root / tiny", durationNanos = 500L, startNanos = 200 * Millis) // whole of `tiny`
    ))
    val byKey = classified.groupBy(_.scopedKey)
    assert(plumbing(byKey("root / big")).map(_.durationNanos) == Seq(500L))
    assert(byKey("root / tiny").forall(!_.isPlumbing))
  }

  test("degenerate inputs: all-zero-duration key is all-main, empty input yields empty output") {
    val classified = PlumbingClassifier.classify(Seq(
      slice("root / zero", durationNanos = 0L),
      slice("root / zero", durationNanos = 0L, startNanos = Millis)
    ))
    assert(classified.forall(!_.isPlumbing))
    assert(PlumbingClassifier.classify(Nil).isEmpty)
  }
}
