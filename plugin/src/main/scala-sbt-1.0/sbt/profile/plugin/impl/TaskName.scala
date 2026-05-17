package sbt.profile.plugin.impl

import sbt.*
import sbt.Def.{ScopedKey, withColor}
import sbt.Keys.taskDefinitionKey

import java.util.concurrent.ConcurrentHashMap

case class ResolvedNames(label: String, scopedKey: String)

object TaskName {

  /** The scoped key a task was derived from, or `None` for a genuinely anonymous task. */
  def transformNode(node: Task[_]): Option[ScopedKey[_]] =
    node.info.attributes get taskDefinitionKey
}

/**
 * Resolves both the short display label and the fully qualified scoped key for a task (with caching).
 *
 * @see [[TaskTimingProgress#anonOwners]]
 * @see [[TaskTimingProgress#calledBy]]
 */
class TaskNameResolver(
    anonOwners: ConcurrentHashMap[Task[_], Task[_]],
    calledBy: ConcurrentHashMap[Task[_], Task[_]]
) {
  private val cache = new ConcurrentHashMap[Task[_], ResolvedNames]()

  def clear(): Unit = cache.clear()

  def resolveNames(task: Task[_]): ResolvedNames = {
    val cached = cache.get(task)
    if (cached != null) return cached

    val names = resolveNames0(task)
    cache.putIfAbsent(task, names)
    cache.getOrDefault(task, names)
  }

  private def resolveNames0(task: Task[_]): ResolvedNames = {
    val scopedKeyOpt = TaskName.transformNode(task)
    val nameOpt = task.info.name

    nameOpt match {
      case Some(n) => ResolvedNames(n, n)
      case None =>
        scopedKeyOpt match {
          case Some(sk) =>
            ResolvedNames(sk.key.label, showScopedKey(sk))
          case None =>
            val parent = Option(anonOwners.get(task)).orElse(Option(calledBy.get(task)))
            parent.map(resolveNames).getOrElse {
              val anon = anonymousName(task)
              ResolvedNames(anon, anon)
            }
        }
    }
  }

  private def anonymousName(node: Task[_]): String =
    "<anon-" + System.identityHashCode(node).toHexString + ">"

  private def showScopedKey(key: ScopedKey[_]): String = {
    def displayShort(project: Reference): String = {
      val trailing = " /"
      project match {
        case BuildRef(_)      => "ThisBuild" + trailing
        case ProjectRef(_, x) => x + trailing
        case _                => Reference.display(project) + trailing
      }
    }
    Scope.display(
      key.scope,
      withColor(key.key.label, None),
      ref => displayShort(ref)
    )
  }
}
