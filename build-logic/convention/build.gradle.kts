plugins {
    `kotlin-dsl`
}

// The plugins themselves come from the module that applies a convention (its plugins block, the versions in
// gradle/libs.versions.toml); here they are only compiled against, as in the Android samples' build-logic.
dependencies {
    compileOnly(libs.android.gradle.api)
    compileOnly(libs.kotlin.gradle.plugin.api)
    compileOnly(libs.detekt.gradle.plugin)
    compileOnly(libs.licensee.gradle.plugin)
    // Phase 14 11-B3: the selection guard's ASM visitor runs inside AGP's instrumentation, on AGP's own ASM classes.
    compileOnly(libs.asm)

    testImplementation(libs.android.gradle.api) {
        // The API only; AGP's implementation is not needed to drive the factory over bytecode.
        exclude(group = "com.android.tools.build", module = "gradle")
    }
    testImplementation(libs.asm)
    testImplementation(libs.junit)
}

// The exact Foundation Android AAR the selection guard patches, so the unit test runs the real factory over the real
// pinned bytecode instead of a hand-written imitation (audit D07; moved from buildSrc in Phase 14 11-B3).
val guardedFoundationAar: Configuration = configurations.create("guardedFoundationAar") {
    isTransitive = false
    isCanBeConsumed = false
}
// The same for the runtime the node count fix is put into.
val guardedRuntimeAar: Configuration = configurations.create("guardedRuntimeAar") {
    isTransitive = false
    isCanBeConsumed = false
}
dependencies {
    add(
        guardedRuntimeAar.name,
        "androidx.compose.runtime:runtime-android:" +
            libs.androidx.compose.runtime.guarded.get().versionConstraint.strictVersion + "@aar"
    )
    add(
        guardedFoundationAar.name,
        "androidx.compose.foundation:foundation-android:" +
            libs.androidx.compose.foundation.guarded.get().versionConstraint.strictVersion + "@aar"
    )
}
tasks.test {
    val aar: FileCollection = guardedFoundationAar
    val runtimeAar: FileCollection = guardedRuntimeAar
    inputs.files(aar, runtimeAar)
    // Phase 14 11-B4: the quality tasks' tests read the repository's inventories and the evidence they name: the lines of
    // build-logic in gradle/test-reads.tsv (the modules' own are declared by quality.TestReads, which this build only makes).
    val repository = rootProject.layout.projectDirectory.dir("..")
    val root = repository.asFile
    root.resolve("gradle/test-reads.tsv").readLines().filter { it.startsWith("build-logic\t") }.map { it.substringAfter('\t') }
        .flatMap { path ->
            if (!path.startsWith("*/")) listOf(root.resolve(path))
            else root.listFiles().orEmpty().filter { it.resolve("build.gradle.kts").isFile }.map { it.resolve(path.removePrefix("*/")) }
        }
        .filter { it.exists() }.sorted()
        .forEach { inputs.dir(it).withPathSensitivity(PathSensitivity.RELATIVE) }
    val repositoryPath = repository.asFile.canonicalPath
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dfutacha.guardedFoundationAar=" + aar.singleFile.absolutePath,
            "-Dfutacha.guardedRuntimeAar=" + runtimeAar.singleFile.absolutePath, "-Dfutacha.repositoryRoot=$repositoryPath")
    })
}

gradlePlugin {
    plugins {
        register("androidBase") {
            id = "futacha.android.base"
            implementationClass = "AndroidBaseConventionPlugin"
        }
        register("detekt") {
            id = "futacha.detekt"
            implementationClass = "DetektConventionPlugin"
        }
        register("composeSelectionGuard") {
            id = "futacha.compose.selection.guard"
            implementationClass = "ComposeSelectionGuardConventionPlugin"
        }
        register("composeNodeCountFix") {
            id = "futacha.compose.node.count.fix"
            implementationClass = "ComposeNodeCountFixConventionPlugin"
        }
        register("quality") {
            id = "futacha.quality"
            implementationClass = "QualityConventionPlugin"
        }
        register("licenses") {
            id = "futacha.licenses"
            implementationClass = "LicensesConventionPlugin"
        }
    }
}
