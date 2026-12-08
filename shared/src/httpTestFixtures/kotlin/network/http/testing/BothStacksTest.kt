package com.valoser.futacha.shared.network.http.testing

import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Runs every test of a subclass once per [HttpStack.implemented] stack (10-9: OkHttp only, now that Ktor is
 * removed). Subclasses declare `class X(stack: HttpStack) : BothStacksTest(stack)`.
 */
@RunWith(Parameterized::class)
abstract class BothStacksTest(val stack: HttpStack) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun stacks(): List<HttpStack> = HttpStack.implemented
    }
}
