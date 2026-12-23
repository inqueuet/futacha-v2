package quality

import org.gradle.api.tasks.testing.Test as TestTask
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Test

/** Every test task of a module has a limit, also one the module registers itself (the statement-log and recorded runs). */
class TestLimitTest {
    @Test fun everyTestTaskHasTheLimitAlsoOneRegisteredLater() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply("java")
        TestLimit.declare(project)
        project.tasks.register("another", TestTask::class.java)
        assertEquals(
            mapOf("test" to TestLimit.LIMIT, "another" to TestLimit.LIMIT),
            project.tasks.withType(TestTask::class.java).associate { it.name to it.timeout.orNull },
        )
    }
}
