package sbt.profile.plugin.impl

import upickle.default.*

import scala.io.Source
import scala.util.Using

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
