package sbt.profile.plugin.impl

import sbt.*
import sbt.Def.ScopedKey
import sbt.Keys.taskDefinitionKey
import sbt.internal.util.RMap

/**
 * sbt 2.x adapter: implements the `ExecuteProgress` SPI and forwards its callbacks into the [[TaskTimingCore]].
 *
 * Name and attributes only exist on concrete [[Task]]s, so other [[TaskId]]s resolve to `None`
 * (mirrors sbt's own [[sbt.internal.AbstractTaskExecuteProgress]]).
 */
class TaskTimingProgress extends TaskTimingCore[TaskId[?]] with ExecuteProgress {

  protected def definedName(node: TaskId[?]): Option[String] =
    node match {
      case t: Task[?] => t.name
      case _          => None
    }

  protected def definedScopedKey(node: TaskId[?]): Option[ScopedKey[?]] =
    node match {
      case t: Task[?] => t.get(taskDefinitionKey)
      case _          => None
    }

  override def initial(): Unit = resetState()

  override def afterRegistered(
      task: TaskId[?],
      allDeps: Iterable[TaskId[?]],
      pendingDeps: Iterable[TaskId[?]]
  ): Unit = recordRegistered(task, pendingDeps)

  override def afterReady(task: TaskId[?]): Unit = ()

  override def beforeWork(task: TaskId[?]): Unit = recordStart(task)

  override def afterWork[A](task: TaskId[A], result: Either[TaskId[A], Result[A]]): Unit =
    recordStop(task, result.left.toOption)

  override def afterCompleted[A](task: TaskId[A], result: Result[A]): Unit = ()

  override def afterAllCompleted(results: RMap[TaskId, Result]): Unit = summarize()

  override def stop(): Unit = ()
}
