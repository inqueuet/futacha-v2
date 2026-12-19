package com.valoser.futacha.shared.notification

/**
 * A notification system that does what Android does with a post, one way at a time, for every module's tests:
 *
 * - [Answer.SHOW]: takes it and shows it.
 * - [Answer.REFUSE]: throws (a SecurityException, as a missing permission does).
 * - [Answer.DROP]: takes it without an error and keeps showing what it showed before (Android drops an update of an app
 *   that updates too fast).
 * - [Answer.LATE]: takes it and shows it only at the next [applyLate] (Android applies a post a little later). A removal
 *   asked after it removes it too, and a post shown after it replaces it: Android applies the posts and removals of an
 *   app in the order they were asked.
 *
 * [answers] gives the answer of each post in turn, then [decide] (by default [SHOW]); [cannotTell] makes it unable to say what it shows,
 * [unreadableLooks] the same for that many looks only, and [lookFails] makes the look throw. [shown] is what the person sees: each id with its content. [remove] is the person
 * swiping one away. FakeNotificationSystemTest checks that each answer does what it says.
 */
class FakeNotificationSystem<C>(
    var answers: MutableList<Answer> = mutableListOf(),
    var cannotTell: Boolean = false,
    var lookFails: Boolean = false,
    var unreadableLooks: Int = 0,
    var decide: (content: C) -> Answer = { Answer.SHOW },
) {
    enum class Answer { SHOW, REFUSE, DROP, LATE }

    private data class Marked<C>(val content: C, val mark: String?)

    private val showing = linkedMapOf<Int, Marked<C>>()
    private val late = mutableListOf<Pair<Int, Marked<C>>>()

    /** Every post the system was asked for, with the answer it got. */
    val asked = mutableListOf<Pair<C, Answer>>()

    /** What the person sees: each id with its content. */
    val shown: Map<Int, C> get() = showing.mapValues { it.value.content }

    /** How many posts got each answer. */
    fun count(answer: Answer): Int = asked.count { it.second == answer }

    /** The person removes [id]. */
    fun remove(id: Int) {
        showing.remove(id)
    }

    /** Something outside shows [content] under [id] with no mark of this run (an earlier process, another post). */
    fun showUnmarked(id: Int, content: C) {
        showing[id] = Marked(content, null)
    }

    /** The late posts are applied now, in order. */
    fun applyLate() {
        late.forEach { (id, marked) -> showing[id] = marked }
        late.clear()
    }

    // The part marks a notification right before it sends it (one thread in the tests): the mark goes with that send.
    private var nextMark: String? = null

    val notifications: AppNotifications<C> = AppNotifications(
        notify = { id, content -> take(id, Marked(content, nextMark.also { nextMark = null })) },
        cancelId = { id ->
            showing.remove(id)
            late.removeAll { it.first == id }
        },
        shown = {
            if (lookFails) throw SecurityException("no access")
            if (unreadableLooks > 0) {
                unreadableLooks--
                return@AppNotifications null
            }
            if (cannotTell) null else showing.mapValues { ShownNotification(it.value.mark, it.value.content) }
        },
        mark = { content, mark -> content.also { nextMark = mark } },
    )

    private fun take(id: Int, marked: Marked<C>) {
        val answer = if (answers.isEmpty()) decide(marked.content) else answers.removeAt(0)
        asked += marked.content to answer
        when (answer) {
            Answer.SHOW -> {
                // Asked after the late ones of the same id: applied after them, so they never show over it.
                late.removeAll { it.first == id }
                showing[id] = marked
            }
            Answer.REFUSE -> throw SecurityException("refused")
            Answer.DROP -> Unit
            Answer.LATE -> late += id to marked
        }
    }
}
