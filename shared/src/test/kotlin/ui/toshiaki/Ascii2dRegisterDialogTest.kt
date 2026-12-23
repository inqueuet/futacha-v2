package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.valoser.futacha.shared.classic.ClassicStore
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The ascii2d registration asked from an image search: it closes and says done only after the save; a failed save
 * keeps it open and says why; a second press while saving saves nothing more. Before, the dialog closed and said
 * 「登録しました」 at once, and the two settings were saved one by one afterwards.
 */
@RunWith(RobolectricTestRunner::class)
class Ascii2dRegisterDialogTest {
    @get:Rule val compose = createComposeRule()

    private val store: ClassicStore = java.lang.reflect.Proxy.newProxyInstance(
        ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)
    ) { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args?.firstOrNull()
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "a store the test never saves to"
            else -> error("the test saves through the save it passes, not ${method.name}")
        }
    } as ClassicStore

    @Test fun itClosesOnlyAfterTheSaveAndStaysOpenWhenItFails() {
        val saves = AtomicInteger()
        val answers = ArrayDeque(listOf(CompletableDeferred<Unit>(), CompletableDeferred()))
        val current = ArrayDeque<CompletableDeferred<Unit>>()
        var registered = 0
        val failures = mutableListOf<String>()
        var open = true
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            if (open) ToshiakiAscii2dRegisterDialog(
                store = store,
                initialEndpoint = "",
                onDismiss = { open = false },
                onRegistered = { registered++; open = false },
                onFailed = { failures += it.message.orEmpty() },
                onInvalid = {},
                save = { _, _ -> saves.incrementAndGet(); val answer = answers.removeFirst(); current += answer; answer.await() },
            )
        }}
        compose.onNodeWithTag("compat-ascii2d-address").performTextReplacement("https://ascii2d.net/search/uri")
        compose.onNodeWithText("登録する").performClick()
        compose.waitUntil(5_000) { saves.get() == 1 }
        // Saving: the button is greyed out, a second press saves nothing more, and nothing is said done yet.
        compose.onNodeWithText("登録する").assertIsNotEnabled()
        compose.onNodeWithText("登録する").performClick()
        compose.waitForIdle()
        assertEquals(1, saves.get())
        assertEquals(0, registered)
        current.removeFirst().completeExceptionally(IOException("disk full"))
        compose.waitUntil(5_000) { failures.isNotEmpty() }
        assertEquals(listOf("disk full"), failures)
        assertEquals(0, registered)
        compose.onNodeWithText("登録する").assertIsEnabled()
        compose.onNodeWithText("登録する").performClick()
        compose.waitUntil(5_000) { saves.get() == 2 }
        current.removeFirst().complete(Unit)
        compose.waitUntil(5_000) { registered == 1 }
        assertEquals(2, saves.get())
    }
}
