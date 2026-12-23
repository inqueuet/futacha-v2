package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Why LocalFunctionReferenceArchitectureTest (app-android) forbids a reference to a composable's own function: the
 * compiler remembers the reference without its captures, so it keeps the first composition's values; a lambda calling
 * the same function is current. Should a compiler release start keying the reference, the first value here changes and
 * the rule may be revisited.
 */
@RunWith(RobolectricTestRunner::class)
class LocalFunctionReferenceFreshnessTest {
    @get:Rule val compose = createComposeRule()

    private var byReference: (() -> Int)? = null
    private var byLambda: (() -> Int)? = null

    @Composable
    private fun Holder(value: Int) {
        fun current() = value
        val latestByReference by rememberUpdatedState(::current)
        val latestByLambda by rememberUpdatedState { current() }
        SideEffect { byReference = { latestByReference() }; byLambda = { latestByLambda() } }
    }

    @Test fun aReferenceKeepsTheFirstCompositionAndALambdaIsCurrent() {
        val value = mutableIntStateOf(1)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { Holder(value.intValue) }}
        compose.runOnIdle { value.intValue = 2 }
        compose.waitForIdle()
        assertEquals(1 to 2, byReference!!() to byLambda!!())
    }

    private val callbacks = mutableListOf<(Int) -> Int>()
    private var suspendCallback: (suspend () -> Int)? = null

    @Composable
    private fun Stable(value: Int) {
        fun plus(other: Int) = value + other
        val callback = rememberCallback { other: Int -> plus(other) }
        val suspending = rememberSuspendCallback { plus(0) }
        SideEffect { callbacks += callback; suspendCallback = suspending }
    }

    @Test fun rememberCallbackIsOneLambdaThatCallsTheNewestFunction() {
        val value = mutableIntStateOf(1)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { Stable(value.intValue) }}
        val first = suspendCallback
        compose.runOnIdle { value.intValue = 2 }
        compose.waitForIdle()
        assertEquals(1, callbacks.distinct().size, "the same lambda in every composition")
        assertEquals(12, callbacks.last()(10))
        assertEquals(first, suspendCallback)
        assertEquals(2, kotlinx.coroutines.runBlocking { suspendCallback!!() })
    }
}
