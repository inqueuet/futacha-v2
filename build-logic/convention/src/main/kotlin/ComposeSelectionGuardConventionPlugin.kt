import com.android.build.api.instrumentation.FramesComputationMode
import com.android.build.api.instrumentation.InstrumentationScope
import com.android.build.api.variant.AndroidComponentsExtension
import com.valoser.futacha.instrumentation.ComposeSelectionGuardFactory
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension

/**
 * The Compose Foundation selection guard (ComposeSelectionGuardFactory) on every variant of the module. Phase 14 11-B3:
 * it lived in buildSrc and app-android registered it by hand; buildSrc is gone and the module applies this id. The
 * registration is bound to the verified Foundation pin (composeFoundationGuard in gradle/libs.versions.toml).
 */
class ComposeSelectionGuardConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        val libs = target.extensions.getByType(VersionCatalogsExtension::class.java).named("libs")
        val pin = libs.findVersion("composeFoundationGuard").orElseThrow {
            IllegalStateException("gradle/libs.versions.toml has no composeFoundationGuard version")
        }
        ComposeSelectionGuardFactory.requireVerifiedFoundation(pin.strictVersion)
        val components = target.extensions.findByType(AndroidComponentsExtension::class.java)
            ?: error("${target.path}: apply futacha.compose.selection.guard after an Android plugin")
        components.onVariants(components.selector().all()) { variant ->
            variant.instrumentation.transformClassesWith(
                ComposeSelectionGuardFactory::class.java,
                InstrumentationScope.ALL
            ) {}
            variant.instrumentation.setAsmFramesComputationMode(
                FramesComputationMode.COMPUTE_FRAMES_FOR_INSTRUMENTED_METHODS
            )
        }
    }
}
