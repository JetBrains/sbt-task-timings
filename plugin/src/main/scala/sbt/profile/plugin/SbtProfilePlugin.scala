package sbt.profile.plugin

import sbt.*
import sbt.Keys.*
import sbt.plugins.JvmPlugin
import sbt.profile.plugin.impl.TaskTimingProgress

/**
 * sbt AutoPlugin that installs a TaskTimingProgress instance
 * at Global scope so it accumulates timings across all projects and commands.
 */
object SbtProfilePlugin extends AutoPlugin {

  override def requires: Plugins = JvmPlugin
  override def trigger: PluginTrigger = allRequirements

  private val timingProgress = new TaskTimingProgress()

  override def globalSettings: Seq[Setting[?]] = Seq(
    progressReports += new Keys.TaskProgress(timingProgress),
    Global / onLoad := { state =>
      timingProgress.logger = Some(state.globalLogging.full)
      (Global / onLoad).value(state)
    }
  )
}
