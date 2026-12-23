import com.android.build.api.dsl.CommonExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

/**
 * The Android settings every module had written out the same way: compileSdk 37.2, Java/Kotlin 11, the project's own Lint
 * checks and the inputs of its unit tests. Apply it after the Android plugin. minSdk, targetSdk and the rest stay in each module (minSdk is a frozen identifier, and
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
        // The project's own Lint checks (:lint-rules) in every Android module, a new one included, without a line of its own.
        target.dependencies.add("lintChecks", target.project(":lint-rules"))
        // What the module's tests read outside its compiled code is an input of its test tasks (gradle/test-reads.tsv).
        quality.TestReads.declare(target)
        quality.TestLimit.declare(target)
        // Every app's release bundle says the commit it was built from (see StampBuildSourceTask), a new app included.
        target.plugins.withId("com.android.application") { stampReleaseBundles(target) }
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

    private fun stampReleaseBundles(target: Project) {
        val root = target.rootProject.layout.projectDirectory.asFile.absolutePath
        fun git(vararg arguments: String) = target.providers.of(quality.GitOutputSource::class.java) {
            parameters.directory.set(root)
            parameters.arguments.set(arguments.toList())
        }
        val commit = git("rev-parse", "HEAD")
        // Tracked changes and untracked files, outside docs/ (the release record itself is written there).
        val clean = git("status", "--porcelain", "--", ".", ":(exclude)docs").map { status ->
            if (status == quality.GitOutputSource.UNKNOWN) status else status.isEmpty().toString()
        }
        val stamp = target.tasks.register("stampBuildSource", quality.StampBuildSourceTask::class.java) {
            this.commit.set(commit)
            this.clean.set(clean)
            outputFile.set(target.layout.buildDirectory.file("build-source/build-source.txt"))
        }
        val components = target.extensions.getByType(com.android.build.api.variant.ApplicationAndroidComponentsExtension::class.java)
        components.onVariants(components.selector().withBuildType("release")) { variant ->
            variant.bundleConfig.addMetadataFile(
                quality.StampBuildSourceTask.METADATA_DIRECTORY,
                stamp.flatMap { it.outputFile },
            )
        }
    }

    companion object {
        /** Read by tools/verify-android-release.py (the platform the release is checked against). */
        const val COMPILE_SDK = 37
        const val COMPILE_SDK_MINOR = 2
    }
}
