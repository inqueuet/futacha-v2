import dev.detekt.gradle.DetektCreateBaselineTask
import dev.detekt.gradle.extensions.DetektExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import quality.CheckDetektBaselineTask

/**
 * Phase 13: static analysis of a module's main sources (config/detekt/detekt.yml). The module's detekt-baseline.xml
 * holds what was found when detekt came in, so only a new finding fails its detekt task; and a line of it that detekt no
 * longer finds fails it too (CheckDetektBaselineTask), so it only holds what is still there. Apply it after dev.detekt.
 * Every module with main sources applies it: the root's detektEveryModule fails for one that does not.
 */
class DetektConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        val main = listOf("src/main/kotlin", "src/main/java").filter { target.file(it).isDirectory }
        val baselineFile = target.file("detekt-baseline.xml")
        target.extensions.configure(DetektExtension::class.java) {
            buildUponDefaultConfig.set(true)
            config.setFrom(target.rootProject.file("config/detekt/detekt.yml"))
            baseline.set(baselineFile)
            source.setFrom(main)
        }
        val current = target.layout.buildDirectory.file("detekt/current-findings.xml")
        val currentFindings = target.tasks.register("detektCurrentFindings", DetektCreateBaselineTask::class.java) {
            description = "Writes what detekt finds now, with no baseline, in the baseline's form."
            setSource(target.files(main))
            baseline.set(current)
            // detekt adds to a baseline that is there and writes none when it finds nothing: an earlier run's must not stay.
            val earlier = current.get().asFile
            doFirst { check(!earlier.exists() || earlier.delete()) { "$earlier could not be deleted" } }
        }
        val checkBaseline = target.tasks.register("checkDetektBaseline", CheckDetektBaselineTask::class.java) {
            group = "verification"
            description = "Fails for a line of detekt-baseline.xml that excuses code that is no longer there."
            baseline.from(baselineFile)
            this.currentFindings.from(currentFindings)
        }
        target.tasks.named("detekt") { dependsOn(checkBaseline) }
    }
}
