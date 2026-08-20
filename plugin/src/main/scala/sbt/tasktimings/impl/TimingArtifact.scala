package sbt.tasktimings.impl

/**
 * A profiling output file kind. Single source of truth for each artifact's filename base and
 * extension, the label shown before the path in the log line, and the system property that exposes
 * its path under scripted tests.
 */
private[impl] sealed abstract class TimingArtifact(
    val baseName: String,
    val logLabel: String,
    val scriptedPropKey: String,
    val extension: String = "json")
private[impl] object TimingArtifact {
  case object Trace  extends TimingArtifact("trace", "Timeline data (Chrome Trace Event Format):", "sbt.task.timings.last.trace")
  case object Report extends TimingArtifact("report", "Timing summary:", "sbt.task.timings.last.report")
  case object TraceLauncher
      extends TimingArtifact("trace", "Open timeline in browser →", "sbt.task.timings.last.trace.html", extension = "html")
}
