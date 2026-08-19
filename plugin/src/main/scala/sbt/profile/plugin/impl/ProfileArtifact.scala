package sbt.profile.plugin.impl

/**
 * A profiling output file kind. Single source of truth for each artifact's filename base and
 * extension, the label shown before the path in the log line, and the system property that exposes
 * its path under scripted tests.
 */
private[impl] sealed abstract class ProfileArtifact(
    val baseName: String,
    val logLabel: String,
    val scriptedPropKey: String,
    val extension: String = "json")
private[impl] object ProfileArtifact {
  case object Trace  extends ProfileArtifact("trace", "Timeline data (Chrome Trace Event Format):", "sbt.profile.last.trace")
  case object Report extends ProfileArtifact("report", "Timing summary:", "sbt.profile.last.report")
  case object TraceLauncher
      extends ProfileArtifact("trace", "Open timeline in browser →", "sbt.profile.last.trace.html", extension = "html")
}
