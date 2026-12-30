import com.android.build.api.instrumentation.FramesComputationMode
import com.android.build.api.instrumentation.InstrumentationScope
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.ApplicationVariant
import com.android.build.api.variant.Component
import com.valoser.futacha.instrumentation.ComposeNodeCountFixFactory
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension

/**
 * Compose's fix of a wrong node count (ComposeNodeCountFixFactory) in the runtime an app ships, and in the runtime the
 * tests of any module run on, so a test meets what the person's phone does. A library ships no runtime of its own.
 */
class ComposeNodeCountFixConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        val libs = target.extensions.getByType(VersionCatalogsExtension::class.java).named("libs")
        val pin = libs.findVersion("composeRuntimeGuard").orElseThrow {
            IllegalStateException("gradle/libs.versions.toml has no composeRuntimeGuard version")
        }
        ComposeNodeCountFixFactory.requireVerifiedRuntime(pin.strictVersion)
        val components = target.extensions.findByType(AndroidComponentsExtension::class.java)
            ?: error("${target.path}: apply futacha.compose.node.count.fix after an Android plugin")
        components.onVariants(components.selector().all()) { variant ->
            if (variant is ApplicationVariant) fix(variant)
            variant.nestedComponents.forEach(::fix)
        }
    }

    private fun fix(component: Component) {
        component.instrumentation.transformClassesWith(ComposeNodeCountFixFactory::class.java, InstrumentationScope.ALL) {}
        component.instrumentation.setAsmFramesComputationMode(FramesComputationMode.COMPUTE_FRAMES_FOR_INSTRUMENTED_METHODS)
    }
}
