package quality

import java.time.Duration
import org.gradle.api.Project
import org.gradle.api.tasks.testing.Test

/**
 * No test run waits for ever. Hundreds of tests wait for a callback or a job with no limit of their own; one whose
 * callback the code stopped calling held its run, and every run queued behind it, for an hour without a word. A test task
 * that runs longer than [LIMIT] is stopped and fails. Longer than any test task takes, so it stops only one that hangs
 * (`jstack` of its worker, before then, says in which test).
 */
object TestLimit {
    val LIMIT: Duration = Duration.ofMinutes(60)

    fun declare(target: Project) {
        target.tasks.withType(Test::class.java).configureEach { timeout.set(LIMIT) }
    }
}
