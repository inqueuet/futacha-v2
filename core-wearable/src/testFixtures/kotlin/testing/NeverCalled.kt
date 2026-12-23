package com.valoser.futacha.shared.testing

import org.junit.rules.ExternalResource
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Proof that a callback was never called, for a test's `@get:Rule val never = NeverCalled()`: a callback that must not
 * run is `{ never("a fetch") }`. A call throws as `error()` did, and is also written down and fails the test at its end.
 *
 * `{ error("no fetch") }` proved nothing where the code under test turns what its callback throws into an answer of its
 * own (a failed fetch, a refused save): the call was made, its error was swallowed, and the test passed.
 */
class NeverCalled : ExternalResource() {
    private val calls = CopyOnWriteArrayList<String>()

    operator fun invoke(what: String): Nothing {
        calls += what
        throw IllegalStateException("called, and must not be: $what")
    }

    public override fun after() {
        if (calls.isNotEmpty()) throw AssertionError("called, and must not be: $calls")
    }
}
