package sbt.profile.plugin.impl

import sbt.*
import sbt.Def.{ScopedKey, withColor}

import java.util.concurrent.ConcurrentHashMap

/** A task's resolved display names: the short label and the fully qualified scoped key. */
case class ResolvedNames(label: String, scopedKey: String)

/**
 * Resolves both the short display label and the fully qualified scoped key for a task (with caching).
 *
 * `Node` is the executor's task-node type (`Task[?]` on sbt 1, `TaskId[?]`on sbt 2).
 *
 * Anonymous tasks resolve to a named parent by walking the `anonOwners`/`calledBy` chains.
 *
 * @param anonOwners       maps an anonymous dependency to the task that registered it
 * @param calledBy         maps a runtime-spawned continuation (`Def.taskDyn`) to the task that produced it
 * @param definedName      the task's explicit name, if any
 * @param definedScopedKey the scoped key the task was derived from, or `None` for a genuinely anonymous task
 */
class TaskNameResolver[Node <: AnyRef](
    anonOwners: ConcurrentHashMap[Node, Node],
    calledBy: ConcurrentHashMap[Node, Node],
    definedName: Node => Option[String],
    definedScopedKey: Node => Option[ScopedKey[?]]
) {
  private val cache = new ConcurrentHashMap[Node, ResolvedNames]()

  def clear(): Unit = cache.clear()

  def resolveNames(task: Node): ResolvedNames = {
    val cached = cache.get(task)
    if (cached != null) return cached

    val names = resolveNames0(task)
    cache.putIfAbsent(task, names)
    cache.getOrDefault(task, names)
  }

  private def resolveNames0(task: Node): ResolvedNames = {
    val scopedKeyOpt = definedScopedKey(task)
    val nameOpt = definedName(task)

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

  private def anonymousName(node: Node): String =
    "<anon-" + System.identityHashCode(node).toHexString + ">"

  private def showScopedKey(key: ScopedKey[?]): String = {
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
