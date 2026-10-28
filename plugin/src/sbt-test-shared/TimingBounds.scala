/**
 * The range of measured durations that a scripted fixture accepts for one task.
 *
 * Every fixture task is a `Thread.sleep(n)`, and the plugin's timer runs around the whole task body.
 * So a correct measurement is `n` plus some extra time.
 *
 * Above `n`: the operating system may wake the thread late, and on sbt 2 the task body also runs the caching work.
 *
 * Below `n`: a shorter measurement normally means a plugin bug, for example the timer stopped
 * too early, or the sleep was counted in another slice. So only 1ms is allowed. That 1ms is
 * needed because the sleep and the timer use different clocks (the OS timer and
 * `System.nanoTime()`), which can differ by less than a millisecond.
 *
 * Example: with `maxUndershootMs = 1` and `maxOverheadMs = 50`, a 50ms sleep is accepted when it
 * measures anything from 49ms to 100ms.
 */
final case class TimingBounds(maxUndershootMs: Double, maxOverheadMs: Double) {

  def accepts(expectedMs: Double, actualMs: Double): Boolean =
    actualMs >= expectedMs - maxUndershootMs && actualMs <= expectedMs + maxOverheadMs

  /** The range for a sum of `count` measurements. Each measurement brings its own undershoot and overhead. */
  def forSum(count: Int): TimingBounds =
    TimingBounds(maxUndershootMs * count, maxOverheadMs * count)

  /** The range as text for diff messages, for example `[-1ms, +50ms]`. */
  def describe: String = f"[-${maxUndershootMs}%.0fms, +${maxOverheadMs}%.0fms]"
}

object TimingBounds {

  val MaxUndershootMs: Double = 1.0

  /**
   * The allowance above the sleep, per sbt line:
   *  - sbt 1.x: the task body is only the sleep. 20ms leaves room for a slow CI machine.
   *  - sbt 2.x: the task body also runs the `ActionCache` work and it can take more time.
   */
  def maxOverheadMs(sbtVersion: String): Double =
    if (sbtVersion.startsWith("1.")) 20.0 else 50.0

  /** The range for the given sbt version. */
  def forSbt(sbtVersion: String): TimingBounds =
    TimingBounds(MaxUndershootMs, maxOverheadMs(sbtVersion))
}
