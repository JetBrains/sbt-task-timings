package sbt.profile.plugin.impl

/**
 * A profiling output file kind. Single source of truth for each artifact's filename base, the noun
 * used in the log line, and the system property that exposes its path under scripted tests.
 */
private[impl] sealed abstract class ProfileArtifact(val baseName: String, val logNoun: String, val scriptedPropKey: String)
private[impl] object ProfileArtifact {
  case object Trace  extends ProfileArtifact("trace", "Trace", "sbt.profile.last.trace")
  case object Report extends ProfileArtifact("report", "Timing report", "sbt.profile.last.report")
}
