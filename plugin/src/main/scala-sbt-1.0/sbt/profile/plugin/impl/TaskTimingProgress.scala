package sbt.profile.plugin.impl

import sbt.*
import sbt.Def.ScopedKey
import sbt.Keys.taskDefinitionKey
import sbt.internal.util.RMap

/**
 * sbt 1.x adapter: implements the `ExecuteProgress[Task]` and forwards its callbacks into the [[TaskTimingCore]].
 */
class TaskTimingProgress extends TaskTimingCore[Task[?]] with ExecuteProgress[Task] {

  protected def definedName(node: Task[?]): Option[String] =
    node.info.name

  protected def definedScopedKey(node: Task[?]): Option[ScopedKey[?]] =
    node.info.attributes get taskDefinitionKey

  override def initial(): Unit = resetState()

  override def afterRegistered(
      task: Task[?],
      allDeps: Iterable[Task[?]],
      pendingDeps: Iterable[Task[?]]
  ): Unit = recordRegistered(task, pendingDeps)

  override def afterReady(task: Task[?]): Unit = ()

  override def beforeWork(task: Task[?]): Unit = recordStart(task)

  override def afterWork[A](task: Task[A], result: Either[Task[A], Result[A]]): Unit =
    recordStop(task, result.left.toOption)

  override def afterCompleted[A](task: Task[A], result: Result[A]): Unit = ()

  override def afterAllCompleted(results: RMap[Task, Result]): Unit = summarize()

  override def stop(): Unit = ()
}
