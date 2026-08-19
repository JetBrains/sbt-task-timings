package sbt.profile.plugin.impl

/**
 * Decides, for each slice, whether it's real work or "plumbing" — the micro steps sbt runs
 * around a task (dependency joins, `Def.taskDyn` machinery). Plumbing slices are moved to the
 * collapsed `"sbt plumbing"` group so they don't clutter the timeline.
 *
 * The rule, applied per scoped key: a slice is plumbing only when BOTH hold —
 *  - it is under 10% of its task's total time ([[MainShareDivisor]])
 *  - it is under 1 ms ([[MainAbsoluteCapNanos]]).
 *
 * Examples:
 *  - `compile` runs as one 30 ms slice plus 100 slices of 0.1 ms (total 40 ms). The 30 ms slice
 *    stays main; every 0.1 ms slice is under 10% of 40 ms and under 1 ms → plumbing.
 *  - A `Def.taskDyn` task runs as a 150 ms body and a 50 ms continuation. The continuation is only
 *    25% of the total — well above 10% → both stay main.
 *  - A 10-second task has a 50 ms step. That step is just 0.5% of the total, but it is over the
 *    1 ms cap → main. The cap means only sub-millisecond slices can ever become plumbing.
 *
 * Classification only sets [[TraceSlice.isPlumbing]] - nothing is dropped or altered,
 * so a task's main + plumbing slices still sum to its report row.
 */
private[impl] object PlumbingClassifier {

  /**
   * A slice is a main slice when `durationNanos * MainShareDivisor >= totalNanos`, i.e. its share
   * of the key's total is at least 1/10 = 10%. Integer math keeps the boundary exact and float-free;
   * an all-zero-duration key degenerates to `0 >= 0` = all main, which is safe.
   */
  private[impl] val MainShareDivisor: Long = 10L

  /** Any instance at or above this duration (1 ms) is main regardless of its share. */
  private[impl] val MainAbsoluteCapNanos: Long = 1000000L

  /**
   * Returns the same slices, in the same order, with [[TraceSlice.isPlumbing]] set per the rule
   * above. Safety net: if every slice of a task would become plumbing (e.g. 100 slices of 0.4 ms
   * and nothing bigger), the longest one stays main — ties broken by earliest start, then lowest
   * tid, then name — so every task in the trace stays visible on the main tracks.
   */
  def classify(slices: Seq[TraceSlice]): Seq[TraceSlice] = {
    val indexed = slices.zipWithIndex

    val plumbingIndices: Set[Int] = indexed
      .groupBy { case (s, _) => s.scopedKey }
      .valuesIterator
      .flatMap { instances =>
        val total = instances.map { case (s, _) => s.durationNanos }.sum
        val demoted = instances.filter { case (s, _) =>
          s.durationNanos * MainShareDivisor < total && s.durationNanos < MainAbsoluteCapNanos
        }
        if (demoted.size == instances.size) {
          val (_, promotedIndex) = demoted.minBy { case (s, _) =>
            (-s.durationNanos, s.startNanos, s.tid, s.name)
          }
          demoted.collect { case (_, i) if i != promotedIndex => i }
        } else {
          demoted.map { case (_, i) => i }
        }
      }
      .toSet

    indexed.map { case (s, i) => s.copy(isPlumbing = plumbingIndices(i)) }
  }
}
