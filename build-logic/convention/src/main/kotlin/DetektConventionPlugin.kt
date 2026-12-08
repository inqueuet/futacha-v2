import dev.detekt.gradle.extensions.DetektExtension
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Phase 13: static analysis of a module's main sources (config/detekt/detekt.yml). The module's detekt-baseline.xml
 * holds what was found when detekt came in, so only a new finding fails its detekt task. Apply it after dev.detekt.
 */
class DetektConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        target.extensions.configure(DetektExtension::class.java) {
            buildUponDefaultConfig.set(true)
            config.setFrom(target.rootProject.file("config/detekt/detekt.yml"))
            baseline.set(target.file("detekt-baseline.xml"))
            val main = listOf("src/main/kotlin", "src/main/java").filter { target.file(it).isDirectory }
            source.setFrom(main)
        }
    }
}
