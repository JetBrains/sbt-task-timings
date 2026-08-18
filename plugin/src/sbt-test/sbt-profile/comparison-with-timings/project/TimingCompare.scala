import upickle.default._

/**
 * Shared scripted test's helper. It diffs the aggregate timing report produced by the plugin
 * against a committed expected file with a duration tolerance.
 */
object TimingCompare {

  case class Expected(name: String, count: Int, durationMs: Long, avgMs: Long, minMs: Long, maxMs: Long)
  object Expected {
    implicit val rw: ReadWriter[Expected] = macroRW
  }

  case class ExpectedSummary(entries: Seq[Expected])
  object ExpectedSummary {
    implicit val rw: ReadWriter[ExpectedSummary] = macroRW
  }

  private def readText(file: java.io.File): String = {
    val src = scala.io.Source.fromFile(file)(scala.io.Codec.UTF8)
    try src.mkString
    finally src.close()
  }

  def readExpected(file: java.io.File): ExpectedSummary =
    read[ExpectedSummary](readText(file))

  /**
   * Diff the expected entries (matched by lowercase label) against the report. Count must match
   * exactly; total duration is allowed `count * toleranceMs`, avg/min/max `toleranceMs` each.
   * Returns human-readable diff messages — empty means the report matches.
   */
  def diff(
      expected: ExpectedSummary,
      report: sbt.profile.plugin.impl.TimingReport,
      toleranceMs: Long = 15
  ): Seq[String] = {
    val diffs = scala.collection.mutable.ListBuffer.empty[String]

    expected.entries.foreach { e =>
      report.entries.find(_.name.toLowerCase == e.name) match {
        case None =>
          diffs += s"missing entry: '${e.name}' expected but not present"
        case Some(entry) =>
          if (entry.stat.count != e.count)
            diffs += s"'${e.name}': count expected=${e.count} actual=${entry.stat.count}"

          def check(field: String, exp: Long, actual: Long, tolerance: Long): Unit = {
            val d = math.abs(actual - exp)
            if (d > tolerance)
              diffs += s"'${e.name}': $field expected=${exp}ms actual=${actual}ms (tolerance=${tolerance}ms, diff=${d}ms)"
          }

          check("duration", e.durationMs, entry.stat.duration, e.count * toleranceMs)
          check("avg", e.avgMs, entry.stat.avg, toleranceMs)
          check("min", e.minMs, entry.stat.min, toleranceMs)
          check("max", e.maxMs, entry.stat.max, toleranceMs)
      }
    }

    diffs.toSeq
  }

  /**
   * Continuation tasks must be attributed to named parents, so `<anon-...>` entries may only
   * appear with a trivial duration (internal sbt anonymous tasks show up with ~0ms and are
   * harmless). Returns a diff message per offending entry.
   */
  def anonEntries(report: sbt.profile.plugin.impl.TimingReport, minDurationMs: Long = 5): Seq[String] =
    report.entries
      .filter(e => e.name.toLowerCase.startsWith("<anon-") && e.stat.duration > minDurationMs)
      .map(e => s"anon entry with non-trivial duration: ${e.name}(${e.stat.duration}ms) — continuation tasks should be attributed to named parents")
}
