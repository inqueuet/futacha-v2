package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Work that must run to its end has an owner that lives as long as its data (CLAUDE.md, ownership 1): a launch with
 * NonCancellable (`scope.launch(NonCancellable) { }`) is refused everywhere. It cuts the work from the scope it was
 * launched in, so nobody owns it: the screen that launched it goes and comes back, and its work runs beside the new
 * screen's, with nothing to wait for or count it. Work that must not be stopped goes to the part that owns the data
 * (a [com.valoser.futacha.shared.util.WorkQueue] with work past its commit, as FutaberPasteboardFiles), and a clean-up in
 * a `finally` uses `withContext(NonCancellable)`, which stays in its caller.
 *
 * A scope made of NonCancellable (`CoroutineScope(NonCancellable + …)`) is the same thing kept in a field: allowed only
 * where its part keeps it and lives as long as what it cleans up, each listed with why.
 */
class DetachedWorkArchitectureTest {
    private val launchWithNonCancellable =
        Regex("""\b(launch|async)\s*\(([^(){}]|\([^()]*\))*\bNonCancellable\b""")
    private val scopeOfNonCancellable =
        Regex("""\bCoroutineScope\s*\(([^(){}]|\([^()]*\))*\bNonCancellable\b""")

    private val ownedScopes = mapOf(
        "OriginalMediaSession.kt" to "close() (once, behind its closed flag) runs the session's last clean-up to its end: it stops the worker and closes the store, and nothing outlives the session to own it",
        "OriginalMediaStore.kt" to "the store's cleanupScope: closes what a reader left, kept by the store, which lives as long as its files",
    )

    private fun found(regex: Regex): Map<String, Int> = ProductionCode.files.mapNotNull { file ->
        val count = regex.findAll(blankCommentsAndStrings(file.text)).count()
        if (count == 0) null else file.nameWithExtension to count
    }.sumByName()

    @Test fun noWorkIsLaunchedCutFromItsScope() {
        assertEquals("launches with NonCancellable (give the work to the part that owns the data)", emptyMap<String, Int>(), found(launchWithNonCancellable))
    }

    @Test fun aScopeOfNonCancellableIsKeptOnlyByAListedPart() {
        val files = found(scopeOfNonCancellable).keys
        assertEquals("scopes of NonCancellable: new ones, or listed ones gone", ownedScopes.keys.sorted(), files.sorted())
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            fun keep() {
                scope.launch(kotlinx.coroutines.NonCancellable) { write() }
                scope.launch(NonCancellable + Dispatchers.IO) { write() }
                scope.async(context = NonCancellable) { write() }
                editOrElse({ it }) { scope.launch(kotlinx.coroutines.NonCancellable) { val _ = delete() } }
            }
            fun fine() {
                scope.launch { withContext(NonCancellable) { close() } }
                launch(Dispatchers.IO) { try { work() } finally { withContext(NonCancellable + Dispatchers.IO) { close() } } }
            }
            private val cleanup = CoroutineScope(NonCancellable + dispatcher)
        """.trimIndent()
        val code = blankCommentsAndStrings(earlier)
        assertEquals(4, launchWithNonCancellable.findAll(code).count())
        assertEquals(1, scopeOfNonCancellable.findAll(code).count())
    }
}
