import com.android.build.api.dsl.CommonExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

/**
 * The Android settings every module had written out the same way: compileSdk 37.2 and Java/Kotlin 11. Apply it
 * after the Android plugin. minSdk, targetSdk and the rest stay in each module (minSdk is a frozen identifier, and
 * the phone, the watch and the profile module differ).
 */
class AndroidBaseConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        val android = target.extensions.findByType(CommonExtension::class.java)
            ?: error("${target.path}: apply futacha.android.base after an Android plugin")
        android.apply {
            compileSdk { version = release(COMPILE_SDK) { minorApiLevel = COMPILE_SDK_MINOR } }
            compileOptions.sourceCompatibility = JavaVersion.VERSION_11
            compileOptions.targetCompatibility = JavaVersion.VERSION_11
        }
        target.tasks.withType(KotlinJvmCompile::class.java).configureEach {
            compilerOptions.jvmTarget.set(JvmTarget.JVM_11)
            // A result a class or file marks with @MustUseReturnValues (a save that says whether it was saved) must be read.
            compilerOptions.freeCompilerArgs.add("-Xreturn-value-checker=check")
            // In the app's own code a result left unread stops the build (write `val _ =` with the reason when it is
            // meant). Tests may leave results unread.
            if (!name.contains("Test")) {
                compilerOptions.freeCompilerArgs.addAll(
                    "-Xwarning-level=RETURN_VALUE_NOT_USED:error",
                    "-Xwarning-level=RETURN_VALUE_NOT_USED_COERCION:error"
                )
            }
        }
    }

    companion object {
        /** Read by tools/verify-android-release.py (the platform the release is checked against). */
        const val COMPILE_SDK = 37
        const val COMPILE_SDK_MINOR = 2
    }
}
