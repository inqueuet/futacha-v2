package com.valoser.futacha.wear.sync

import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** One send to the phone answers exactly once, under one deadline, telling "not sent" from "sent, answer unknown". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommandSendTest {
    private class Phone(private val id: String) : Node {
        override fun getId() = id
        override fun getDisplayName() = id
        override fun isNearby() = true
    }

    private class Info(private val nodes: Set<Node>) : CapabilityInfo {
        override fun getName() = "futacha_phone_v2"
        override fun getNodes() = nodes
    }

    private class FakeRoute(private val throwingLookup: Boolean = false, private val throwingSends: Set<String> = emptySet()) : CommandRoute {
        val lookup = TaskCompletionSource<CapabilityInfo>()
        val sends = linkedMapOf<String, TaskCompletionSource<Int>>()
        override fun reachablePhones(): Task<CapabilityInfo> {
            if (throwingLookup) throw IllegalStateException("lookup")
            return lookup.task
        }
        override fun messagePhone(nodeId: String, path: String, payload: ByteArray): Task<Int> {
            if (nodeId in throwingSends) throw IllegalStateException("send")
            return TaskCompletionSource<Int>().also { sends[nodeId] = it }.task
        }
    }

    private class Run(route: CommandRoute) {
        val answers = mutableListOf<String>()
        var deadline: (() -> Unit)? = null
        var deadlineMillis = 0L
        init {
            CommandSend(route, schedule = { millis, block -> deadlineMillis = millis; deadline = block }, post = { it() },
                listeners = { it.run() }, pickTargets = { it }).run("/p", byteArrayOf(1), onSent = { answers += "sent" },
                onNotSent = { answers += it.name })
        }
    }

    @Test fun aLookupThatNeverAnswersEndsAtTheDeadlineAndALateOneSendsNothing() {
        val route = FakeRoute()
        val run = Run(route)
        assertEquals(WATCH_COMMAND_SEND_DEADLINE_MILLIS, run.deadlineMillis)
        run.deadline!!()
        assertEquals(listOf("NotConnected"), run.answers)
        route.lookup.setResult(Info(setOf(Phone("a"))))
        assertTrue("a send started after the deadline", route.sends.isEmpty())
        assertEquals(1, run.answers.size)
    }

    @Test fun aFailedOrThrowingLookupOrNoPhoneIsNotSentOnce() {
        for (case in listOf("failed", "threw", "none")) {
            val route = FakeRoute(throwingLookup = case == "threw")
            val run = Run(route)
            when (case) {
                "failed" -> route.lookup.setException(IllegalStateException("lookup"))
                "none" -> route.lookup.setResult(Info(emptySet()))
            }
            run.deadline!!()
            assertEquals(case, listOf("NotConnected"), run.answers)
        }
    }

    /**
     * Two phones, each taking the message, failing, throwing at once or never answering, with the deadline coming before
     * or after the answers: one answer every time, and the right one.
     */
    @Test fun everyMixOfSendAnswersAndTheDeadlineAnswersOnce() {
        val kinds = listOf("took", "failed", "threw", "never")
        var cases = 0
        for (a in kinds) for (b in kinds) for (deadlineFirst in listOf(true, false)) {
            val outcomes = mapOf("a" to a, "b" to b)
            val route = FakeRoute(throwingSends = outcomes.filterValues { it == "threw" }.keys)
            val run = Run(route)
            route.lookup.setResult(Info(setOf(Phone("a"), Phone("b"))))
            fun answerSends() = outcomes.forEach { (node, kind) ->
                when (kind) {
                    "took" -> route.sends.getValue(node).setResult(1)
                    "failed" -> route.sends.getValue(node).setException(IllegalStateException("send"))
                }
            }
            if (deadlineFirst) { run.deadline!!(); answerSends() } else { answerSends(); run.deadline!!() }
            val kindsSent = outcomes.values
            val expected = when {
                kindsSent.all { it == "threw" } -> "NotConnected"
                deadlineFirst -> "Unconfirmed"
                "took" in kindsSent -> "sent"
                "never" in kindsSent -> "Unconfirmed"
                else -> "NotConnected"
            }
            assertEquals("$outcomes deadlineFirst=$deadlineFirst", listOf(expected), run.answers)
            cases++
        }
        assertEquals(32, cases)
    }

    @Test fun theDeadlineEndsBeforeTheWaitForADeletesAnswer() {
        assertTrue(WATCH_COMMAND_SEND_DEADLINE_MILLIS < WATCH_LIST_REMOVE_ANSWER_WAIT_MILLIS)
    }
}
