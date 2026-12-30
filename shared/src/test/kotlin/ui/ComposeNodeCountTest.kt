package com.valoser.futacha.shared.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.layout.SubcomposeSlotReusePolicy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner

/**
 * A part that changes, a box whose children change in number, and a part after the box: the shape of the viewer's picture
 * page. The runtime 1.13.1 counted the box as its children, and removed or placed what follows at a wrong index (seen as
 * a crash in the pager). The build puts Compose's own fix in (`ComposeNodeCountFixFactory`); this tries every state of
 * the page into every other, in a page used again and in an ordinary redraw.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class ComposeNodeCountTest(private val from: Int, private val pageUsedAgain: Boolean) {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Composable private fun Part(name: String) = Box(Modifier.size(5.dp).testTag(name))
    @Composable private fun Before() { LaunchedEffect(Unit) {} }
    @Composable private fun After(shown: Boolean) { if (shown) Part("after") }

    private fun parts(state: Int) = listOfNotNull(
        "box", "first".takeIf { state and 1 != 0 }, "second".takeIf { state and 2 != 0 },
        "third".takeIf { state and 4 != 0 }, "after".takeIf { state and 8 != 0 }
    )

    private fun tags(node: SemanticsNode): List<String> =
        listOfNotNull(node.config.getOrNull(SemanticsProperties.TestTag)) + node.children.flatMap(::tags)

    @Test fun whatFollowsABoxStaysInItsPlace() {
        var page by mutableStateOf(0)
        var shown by mutableStateOf<Pair<Int, Int>?>(null)
        rule.setContent {
            WithTestLastingWork {
                // A layout of its own for each pair: one broken pair leaves nothing to the next.
                key(page) {
                    SubcomposeLayout(remember { SubcomposeLayoutState(SubcomposeSlotReusePolicy(1)) }) { constraints ->
                        val now = shown
                        val placed = if (now == null) emptyList() else subcompose(if (pageUsedAgain) now.first else 0) {
                            val (id, state) = now
                            BoxWithConstraints(Modifier.fillMaxSize()) {
                                key(id) { Before() }
                                Box(Modifier.size(maxWidth, maxHeight).testTag("box")) {
                                    if (state and 1 != 0) Part("first")
                                    if (state and 2 != 0) Part("second")
                                    if (state and 4 != 0) Part("third")
                                }
                                After(state and 8 != 0)
                            }
                        }.map { it.measure(constraints) }
                        layout(100, 100) { placed.forEach { it.place(0, 0) } }
                    }
                }
            }
        }
        for (to in 0..15) {
            page = to
            for ((id, state) in listOf(1 to from, 2 to to, 3 to from)) {
                if (pageUsedAgain) { shown = null; rule.waitForIdle() }
                shown = id to state
                rule.waitForIdle()
                assertEquals(parts(state), tags(rule.onRoot().fetchSemanticsNode()), "$from to $to, step $id")
            }
        }
    }

    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, page used again: {1}")
        fun all() = (0..15).flatMap { listOf(arrayOf<Any>(it, true), arrayOf<Any>(it, false)) }
    }
}
