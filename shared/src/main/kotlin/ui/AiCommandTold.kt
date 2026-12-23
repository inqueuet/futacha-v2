package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.util.Logger
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs one AI command (its plan, the reads the plan needs, and the run) so that no failure escapes: a failure is
 * logged and handed to [failed] with the words the person is told ([buildAiCommandUnexpectedFailureMessage]), and only a
 * cancellation goes on. Every mode's runner goes through it (`AiCommandTargetArchitectureTest`): the commands arrive from
 * Compose effects and scopes with no handler, where an escaping failure closes the app (ふたばー風's saved-thread delete
 * read the saved threads outside its catch, and an index lock that timed out closed the app).
 *
 * Inline, so the same part runs a suspending plan and toshiaki's non-suspending one on the caller's own thread.
 */
@Suppress("TooGenericExceptionCaught") // every failure of a run is told; a cancellation is rethrown
internal inline fun <T> runAiCommandTold(
    tag: String,
    command: FutachaAiCommand,
    failed: (message: String) -> T,
    block: () -> T
): T = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Throwable) {
    Logger.e(tag, "AI command failed: ${command.action.id}", error)
    failed(buildAiCommandUnexpectedFailureMessage(error))
}
