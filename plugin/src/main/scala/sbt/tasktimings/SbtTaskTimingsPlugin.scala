package sbt.tasktimings

import sbt.*
import sbt.Keys.*
import sbt.plugins.JvmPlugin
import sbt.tasktimings.impl.TaskTimingProgress

/**
 * sbt AutoPlugin that installs a TaskTimingProgress instance
 * at Global scope so it accumulates timings across all projects and commands.
 */
object SbtTaskTimingsPlugin extends AutoPlugin {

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
