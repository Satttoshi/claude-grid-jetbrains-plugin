package dev.claudegrid.board

import dev.claudegrid.board.BoardTasks.Shown
import dev.claudegrid.state.BoardLinkState
import dev.claudegrid.state.GridState
import dev.claudegrid.state.OnAccept

/**
 * The approved tasks in the order in which they are to start: the order of the user, except that a task pulls up what it
 * needs. The user decides what is important; Claude only finds out what depends on what ([LinkFinder]).
 *
 * It is all kept on this computer, like the approvals. On the EDT.
 */
internal class BoardQueue(private val memory: () -> GridState, private val shown: (ListedTask) -> Shown?) {
    /** Why a task should not start yet, or not next to [other]. */
    class Tie(val link: BoardLinkState, val other: ListedTask, /** It holds the task up right now. */ val holds: Boolean)

    private fun isReady(task: ListedTask) = shown(task) == Shown.READY

    /** The approved tasks in [list], the next one first. */
    fun of(list: TaskList): List<ListedTask> {
        val ready = list.tasks.filter(::isReady).associateBy { it.key }
        return inOrder(wanted(ready.keys), needs(links(list))).map(ready::getValue)
    }

    /** The order of the user. What they never had in it, such as tasks approved with an older version, comes last. */
    private fun wanted(ready: Set<String>): List<String> = memory().boardQueue.filter { it in ready }.let { it + (ready - it.toSet()) }

    /** The links that count: the user has not removed them, and both texts are still the ones that were compared. */
    fun links(list: TaskList): List<BoardLinkState> {
        if (!memory().boardLinking) return emptyList()
        val texts = textsOf(list)
        return memory().boardLinks.filter { !it.removed && texts[it.task] == it.taskText && texts[it.other] == it.otherText }
    }

    private fun textsOf(list: TaskList) = list.tasks.filter { it.number != null }.associate { it.key to it.fingerprint }

    /** What holds [task] up, or will. [queue] is the order of the approved ones. */
    fun ties(task: ListedTask, list: TaskList, queue: List<ListedTask>): List<Tie> {
        val tasks = list.tasks.associateBy { it.key }
        return links(list).mapNotNull { link ->
            val other = when (task.key) {
                link.task -> link.other
                link.other -> link.task.takeIf { link.apart }
                else -> null
            }?.let(tasks::get) ?: return@mapNotNull null
            val now = shown(other)
            when {
                // Once it is reported the work is there, whether the user has looked at it or not. One that was sent back is to change again.
                // What is in a pull request is only there once the user has accepted that.
                !link.apart -> Tie(link, other, holds = true).takeIf { now in OPEN || now == Shown.CHECK && memory().boardOnAccept == OnAccept.MERGE }
                now in AT_WORK -> Tie(link, other, holds = true)
                // Said only once, at the one that comes later.
                memory().maxParallel > 1 && now == Shown.READY && comesBefore(other, task, queue) -> Tie(link, other, holds = false)
                else -> null
            }
        }
    }

    private fun comesBefore(one: ListedTask, other: ListedTask, queue: List<ListedTask>) =
        queue.indexOfFirst { it.key == one.key } < queue.indexOfFirst { it.key == other.key }

    /** A task was approved: it goes to the end. */
    fun append(list: TaskList, key: String) = keep(list, wanted(readyIn(list)) - key + key)

    /** A task was stopped or put back: it was at work already, so it is the next one again. */
    fun prepend(list: TaskList, key: String) = keep(list, listOf(key) + (wanted(readyIn(list)) - key))

    /** Puts [task] in front of the one with the key [before], or at the end. */
    fun move(list: TaskList, task: ListedTask, before: String?) {
        if (!isReady(task)) throw BoardProblem("Only approved tasks have an order.")
        val others = of(list).map { it.key } - task.key
        val at = if (before == null) others.size else others.indexOf(before)
        if (at < 0) throw BoardProblem("The order has changed in the meantime. Look at it again.")
        val now = others.take(at) + task.key + others.drop(at)
        // Whoever puts a task in front of the one it needs knows better.
        remove(list) { !it.apart && it.task in now && it.other in now && now.indexOf(it.task) < now.indexOf(it.other) }
        keep(list, now)
    }

    private fun readyIn(list: TaskList) = list.tasks.filter(::isReady).mapTo(LinkedHashSet()) { it.key }

    /** What is at work stays in front: if it cannot be started after all, it is the next one again. */
    private fun keep(list: TaskList, ready: List<String>) {
        val there = list.tasks.mapTo(mutableSetOf()) { it.key }
        memory().boardQueue = (memory().boardQueue.filter { it !in ready && it in there } + ready).toMutableList()
    }

    /** Takes away what holds the tasks with these keys back from each other. */
    fun unlink(list: TaskList, one: String, other: String) = remove(list) { setOf(it.task, it.other) == setOf(one, other) }

    private fun remove(list: TaskList, which: (BoardLinkState) -> Boolean) {
        val gone = links(list).filter(which)
        if (gone.isEmpty()) return
        // Only a list that is not equal to the old one is saved, so nothing may be changed inside of it.
        memory().boardLinks = memory().boardLinks.mapTo(mutableListOf()) { link ->
            if (gone.none { it === link }) link else BoardLinkState().also { it.copyFrom(link); it.removed = true }
        }
    }

    /**
     * Keeps what was [found] about the tasks [compared] with all others. [texts] are the fingerprints that were read, by key.
     * What the user has removed stays that way, and no tasks may wait for each other.
     */
    fun learn(list: TaskList, compared: Set<String>, texts: Map<String, String>, found: List<TaskLink>) {
        val now = textsOf(list)
        val links = memory().boardLinks.filterTo(mutableListOf()) { link ->
            val outdated = now[link.task].let { it != null && it != link.taskText } || now[link.other].let { it != null && it != link.otherText }
            !outdated && (link.removed || link.task !in compared && link.other !in compared)
        }
        for (link in found) {
            if (links.any { setOf(it.task, it.other) == setOf(link.task, link.other) }) continue
            if (!link.apart && needs(link.other, link.task, needs(links.filter { !it.removed }))) continue
            links += BoardLinkState().apply {
                task = link.task
                taskText = texts[link.task]
                other = link.other
                otherText = texts[link.other]
                apart = link.apart
                why = link.why
            }
        }
        memory().boardLinks = links.takeLast(MAX_LINKS).toMutableList()
    }

    /** The task with this [key] is gone, and its number may be given to another one. */
    fun forget(key: String) {
        memory().boardQueue = memory().boardQueue.filterTo(mutableListOf()) { it != key }
        memory().boardLinks = memory().boardLinks.filterTo(mutableListOf()) { it.task != key && it.other != key }
    }

    companion object {
        /** Until then, what a task needs is not there. */
        private val OPEN = setOf(Shown.READY, Shown.WORKING, Shown.ASK, Shown.STUCK, Shown.SENT)
        private val AT_WORK = setOf(Shown.WORKING, Shown.ASK)
        private const val MAX_LINKS = 500

        private fun needs(links: List<BoardLinkState>): Map<String, Set<String>> =
            links.filter { !it.apart }.groupBy({ it.task.orEmpty() }, { it.other.orEmpty() }).mapValues { it.value.toSet() }

        /** [wanted], but with everything a task needs right in front of it, unless it comes earlier anyway. */
        fun inOrder(wanted: List<String>, needs: Map<String, Set<String>>): List<String> {
            val order = LinkedHashSet<String>()
            val begun = mutableSetOf<String>()
            fun take(key: String) {
                if (!begun.add(key)) return
                needs[key]?.let { needed -> wanted.filter { it in needed }.forEach(::take) }
                order += key
            }
            wanted.forEach(::take)
            return order.toList()
        }

        /** Whether [one] needs [other], also through tasks in between. */
        fun needs(one: String, other: String, needs: Map<String, Set<String>>): Boolean {
            val seen = mutableSetOf<String>()
            fun leads(from: String): Boolean = from == other || seen.add(from) && needs[from].orEmpty().any(::leads)
            return leads(one)
        }
    }
}
