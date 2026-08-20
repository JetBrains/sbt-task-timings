import upickle.default._

/**
 * Shared scripted test's helper. It converts a produced Chrome trace into a normalized, comparable summary
 * (dropping volatile fields — thread ids, timestamps, and sub-`floorMs` plumbing) and diffs it against
 * a committed expected file with a duration tolerance.
 */
object TraceCompare {

  /**
   * One scoped key's normalized contribution to the trace.
   *
   * Entries are keyed by [[scopedKey]] (e.g.`root / Compile / compile`) rather than by label, so a single label spanning several scoped keys
   * (e.g. `compile` in both `foo / Compile / compile` and `bar / Compile / compile`) yields one entry
   * per key and its durations are asserted against exactly that key.
   *
   * @param scopedKey   fully qualified `args.scopedKey` (the entry identity)
   * @param name        lowercased slice label (informational; derivable from the key)
   * @param occurrences number of surviving slices for this scoped key
   * @param durationsMs per-slice durations in milliseconds, ascending
   */
  case class Entry(scopedKey: String, name: String, occurrences: Int, durationsMs: Seq[Double])
  object Entry {
    implicit val rw: ReadWriter[Entry] = macroRW
  }

  case class Summary(entries: Seq[Entry])
  object Summary {
    implicit val rw: ReadWriter[Summary] = macroRW
  }

  private def readText(file: java.io.File): String = {
    val src = scala.io.Source.fromFile(file)(scala.io.Codec.UTF8)
    try src.mkString
    finally src.close()
  }

  /**
   * Project the produced trace file into a [[Summary]]. Keeps all complete-event
   * (`ph:X`) slices, groups them by `args.scopedKey`, and records the label, occurrences, and
   * per-slice durations (ms, ascending). Entries are sorted by scoped key for stable output.
   */
  def fromTraceFile(file: java.io.File): Summary = {
    val slices = ujson.read(readText(file))("traceEvents").arr
      .filter(e => e.obj.get("ph").map(_.str).contains("X"))

    val entries = slices
      .groupBy(_("args")("scopedKey").str)
      .toSeq
      .sortBy { case (scopedKey, _) => scopedKey }
      .map { case (scopedKey, ss) =>
        Entry(
          scopedKey = scopedKey,
          name = ss.head("name").str.toLowerCase, // label is uniform within a scoped key
          occurrences = ss.size,
          durationsMs = ss.map(_("dur").num / 1000.0).sorted.toSeq
        )
      }

    Summary(entries)
  }

  def readExpected(file: java.io.File): Summary =
    read[Summary](readText(file))

  /**
   * Compare `expected` against `actual`, returning human-readable diffs (empty ⇒ match). Every key listed in `expected`
   * must be present with the matching `name` and `occurrences`, and durations lining up (sorted, pairwise) within a fixed
   * 15ms tolerance. Matching the exact count also catches a slice landing under the wrong key: if a `Def.taskDyn` continuation
   * fails to attach to its named parent and falls back to `<anon-…>`, the parent ends up with fewer slices than expected and the diff fails.
   *
   * @param strict controls what happens to scoped keys present in `actual` but NOT in `expected`:
   *   - `true`: each is reported as an unexpected entry diff. Use this to assert that the plugin
   *     emitted exactly the listed keys and nothing else — e.g. that a threshold filtered all
   *     sub-threshold noise, or that a specific task was absent.
   *   - `false` (default): they are ignored.
   */
  def diff(expected: Summary, actual: Summary, strict: Boolean = false): Seq[String] = {
    val toleranceMs = 15.0
    val exp = expected.entries.map(e => e.scopedKey -> e).toMap
    val act = actual.entries.map(e => e.scopedKey -> e).toMap
    val diffs = scala.collection.mutable.ListBuffer.empty[String]

    (exp.keySet -- act.keySet).toSeq.sorted.foreach { k =>
      diffs += s"missing entry: '$k' expected but not present"
    }

    if (strict) {
      (act.keySet -- exp.keySet).toSeq.sorted.foreach { k =>
        val a = act(k)
        diffs += s"unexpected entry: '$k' (${a.name}) present but not expected — ${a.occurrences} slice(s)"
      }
    }

    (exp.keySet intersect act.keySet).toSeq.sorted.foreach { k =>
      val e = exp(k)
      val a = act(k)
      if (e.name != a.name)
        diffs += s"'$k': name expected=${e.name} actual=${a.name}"
      if (e.occurrences != a.occurrences)
        diffs += s"'$k': occurrences expected=${e.occurrences} actual=${a.occurrences}"

      val ed = e.durationsMs.sorted
      val ad = a.durationsMs.sorted
      if (ed.size != ad.size) {
        diffs += s"'$k': duration sample size expected=${ed.size} actual=${ad.size}"
      } else {
        ed.zip(ad).foreach { case (x, y) =>
          if (math.abs(x - y) > toleranceMs)
            diffs += f"'$k': duration ${y}%.1fms not within ${toleranceMs}%.1fms of expected ${x}%.1fms"
        }
      }
    }

    diffs.toSeq
  }
}
