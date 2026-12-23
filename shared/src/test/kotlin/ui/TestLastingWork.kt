package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob

/**
 * Gives [content] lasting work the Compose test runs: the process's own is on `Dispatchers.Main`, which a Compose test
 * takes over with its own dispatcher, so work started there never ran in a test. Here it runs on the composition's
 * dispatcher, which the test drives, on the main thread as in the app. The composition lives through the test, so the
 * work outlives the screens inside it as it does in the app. Under a supervisor, as the process's is: a failed `async`
 * fails only its own answer (the composition's plain job let one failed save cancel all the test's lasting work, so a
 * dialog never saw its failure and stayed greyed out).
 */
@Composable
internal fun WithTestLastingWork(content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val lastingWork = remember(scope) {
        LastingWork.onTheTestsScope(CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job])))
    }
    CompositionLocalProvider(LocalLastingWork provides lastingWork, content = content)
}
