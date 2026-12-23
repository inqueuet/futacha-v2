// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.android.dynamic.feature) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.firebase.crashlytics) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.licensee) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    id("futacha.quality")
}

// 2-3 #4: settings.gradle.kts pins R8 9.5.34 over the R8 AGP 9.5.3 bundles (9.5.29, the compat VerifyError of 12-4).
// A newer AGP bundles a newer R8, which the pin would silently replace with an older one; so any AGP but 9.5.3 stops
// here until the pin is checked again (raised, or removed when the bundled R8 is past 9.5.34). Gemini 12-07 Low: an
// AGP 9.5.2 (a newer R8 too) passed the earlier "9.5." check. Phase 14 stage 6: AGP 9.5.3 still bundles R8 9.5.29
// (r8-version.properties in its builder jar), so the 9.5.34 pin stays the newer one.
check(com.android.Version.ANDROID_GRADLE_PLUGIN_VERSION == "9.5.3") {
    "AGP ${com.android.Version.ANDROID_GRADLE_PLUGIN_VERSION}: check the R8 9.5.34 pin in settings.gradle.kts against " +
        "the R8 this AGP bundles, then change this guard"
}


// Phase 14 11-B4: validateQualityContracts and verifyReleaseReadiness are typed tasks registered by futacha.quality
// (build-logic: QualityConventionPlugin, quality.ValidateQualityContractsTask, quality.VerifyReleaseReadinessTask).
val validateQualityContracts = tasks.named("validateQualityContracts")

// Phase 2 guard (docs/archive/v2-phase2-plan.md P2-0): manifest components, @Serializable class names, Workers,
// Wear Data Layer paths and the database version must stay the same. Golden files: quality/identifiers.
val verifyIdentifiers by tasks.registering(Exec::class) {
    group = "verification"
    dependsOn(
        ":app-android:processReleaseMainManifest", ":app-wear:processReleaseMainManifest",
        ":app-android:assembleDebug", ":app-wear:assembleDebug",
        // 12-11: the unit tests write the field names of every recorded serializer (build/identifiers/fields*.txt).
        ":app-android:testDebugUnitTest", ":app-wear:testDebugUnitTest"
    )
    commandLine("python3", rootProject.file("tools/verify-identifiers.py"))
}

// 2026-12-19: ART stops the process in a method past 65,535 code units, and a coroutine's body grows with each
// suspension (toshiaki's thread load reached 66,930 in the debug build and every device test opening a thread crashed).
// Every method of the built debug apps and their device tests stays well below (tools/check-dex-method-sizes.py).
val checkDexMethodSizes by tasks.registering(Exec::class) {
    group = "verification"
    description = "Fails when a method of the built reference app comes near the size ART can run."
    dependsOn(":app-android:assembleDebug", ":app-android:assembleDebugAndroidTest", ":app-wear:assembleDebug")
    val script = file("tools/check-dex-method-sizes.py")
    val apks = listOf(
        "app-android/build/outputs/apk/debug/app-android-debug.apk",
        "app-android/build/outputs/apk/androidTest/debug/app-android-debug-androidTest.apk",
        "app-wear/build/outputs/apk/debug/app-wear-debug.apk",
    ).map { file(it) }
    inputs.file(script)
    inputs.files(apks)
    commandLine(listOf("python3", "-I", script.absolutePath) + apks.map { it.absolutePath })
}

// Owner 2026-12-10: every written library version is the newest official stable release (or has none yet). Reads the
// Maven repositories' metadata; -PskipLatestVersionCheck=true skips it without a network (the gate then does not count).
val checkLatestVersions by tasks.registering(Exec::class) {
    group = "verification"
    // A local value: a lambda that captures a script-level one cannot go into the configuration cache.
    val skipLatestVersionCheck = providers.gradleProperty("skipLatestVersionCheck").map { it.toBoolean() }.orElse(false)
    description = "Fails when a version in libs.versions.toml or audited-runtime-versions.tsv is behind the newest stable."
    onlyIf("not skipped with -PskipLatestVersionCheck=true") { !skipLatestVersionCheck.get() }
    inputs.files("gradle/libs.versions.toml", "gradle/audited-runtime-versions.tsv", "tools/check-latest-versions.py")
    // New releases appear without any input changing.
    outputs.upToDateWhen { false }
    commandLine("python3", rootProject.file("tools/check-latest-versions.py"))
}

// The Foundation bytecode rewriter's own tests (audit D07): compiling it does not show the rewrite still works on the
// guarded Foundation. Phase 14 11-B3: the rewriter moved from buildSrc (run as a nested build) into build-logic.
val buildLogicTest = gradle.includedBuild("build-logic").task(":convention:test")

// Lint in every Android module, the list taken from the build itself (each module with a lintDebug task: a new module is
// in without a line here), and then each module's report told: its findings, or that it has no report (2026-12-15: the
// checks of each push ran Lint on the two apps only; :shared's findings were in no report anyone read).
val lintEveryModule by tasks.registering(Exec::class) {
    group = "verification"
    description = "Runs lintDebug in every Android module and says each module's findings, failing for a missing report."
    val linted = provider { subprojects.filter { "lintDebug" in it.tasks.names }.sortedBy { it.path } }
    dependsOn(linted.map { modules -> modules.map { "${it.path}:lintDebug" } })
    val script = file("tools/dev/lint-reports.py")
    val moduleDirs = linted.map { modules -> modules.map { it.projectDir.absolutePath } }
    inputs.file(script)
    doFirst { commandLine(listOf("python3", "-I", script.absolutePath) + moduleDirs.get()) }
}

// detekt on every module with main sources, the list taken from the build itself: a module that does not apply
// futacha.detekt has no detekt task, and Gradle fails here by its name (:core-wearable, :ai-ort, :lint-rules and
// :baselineprofile were outside it while the gate and the CI named three modules by hand).
val detektEveryModule by tasks.registering {
    group = "verification"
    description = "Runs detekt in every module with main sources, failing for a module without it."
    dependsOn(subprojects.filter { module -> listOf("kotlin", "java").any { module.file("src/main/$it").isDirectory } }
        .map { "${it.path}:detekt" })
}

tasks.register("qualityGate") {
    group = "verification"
    description = "Runs contract validation, deterministic tests, Android lint, and the debug build."
    dependsOn(
        validateQualityContracts,
        verifyIdentifiers,
        checkDexMethodSizes,
        ":shared:check",
        ":app-android:testDebugUnitTest",
        ":app-android:lintDebug",
        detektEveryModule,
        ":app-android:assembleDebug",
        checkLatestVersions,
        // The watch and the shared watch protocol were outside the gate (P0-8).
        ":app-wear:testDebugUnitTest",
        ":app-wear:lintDebug",
        ":core-wearable:check",
        buildLogicTest,
        // Phase 14 11-B5: allowed licences (licensee) and every packaged library in the in-app notices.
        "verifyLicenseNotices",
        // The project's own Lint checks find what they are meant to (every Android module's lintDebug runs them).
        ":lint-rules:test",
        lintEveryModule
    )
}
// Transitive runtime/test libraries raised above what their dependents ask for, across Android and Wear.
// Buildscript/plugin dependencies retain their upstream compatibility graph. Exact module pins also cover
// platform-specific KMP publications. Owner 2026-12-10: no dependency locking; the written versions (this table and
// libs.versions.toml) stay on the newest official stable releases, which checkLatestVersions enforces.
val auditedRuntimeVersions = file("gradle/audited-runtime-versions.tsv")
    .readLines().drop(1).filter { it.isNotBlank() }
    .associate { line -> line.split('\t').let { it[0] to it[1] } }
// Phase 14 stage 6 (2026-12-10): one Kotlin compile at a time across the build. All compiles share the one Kotlin daemon
// (gradle.properties: 3 GB). A clean build ran :shared's debug and release compiles together and both stopped with
// "GC overhead limit exceeded" (Mac and Ubuntu; still at 4.5 GB), while each alone takes about 175 s within 3 GB
// (Ubuntu, measured). Builds that had compiled :shared before never met it.
abstract class KotlinCompileSlot : BuildService<BuildServiceParameters.None>
val kotlinCompileSlot = gradle.sharedServices.registerIfAbsent("kotlinCompileSlot", KotlinCompileSlot::class) {
    maxParallelUsages.set(1)
}
subprojects {
    tasks.configureEach {
        if (name.startsWith("compile") && name.endsWith("Kotlin")) usesService(kotlinCompileSlot)
    }
    // The app shows no ads and sends no advertising ID: Firebase Analytics reads the ID only when this client library
    // is on the classpath. Every module, not only the two apps: since 11-8 the ONNX Runtime's module (:ai-ort, packaged
    // by :feature_ai) resolved its own graph without these excludes and put AdvertisingIdClient back into the release
    // (Phase 11 audit, A2). verify-android-release.py checks the built artifact.
    configurations.configureEach {
        exclude(group = "com.google.android.gms", module = "play-services-ads")
        exclude(group = "com.google.android.gms", module = "play-services-ads-api")
        exclude(group = "com.google.android.gms", module = "play-services-ads-base")
        exclude(group = "com.google.android.gms", module = "play-services-ads-identifier")
        exclude(group = "com.google.android.gms", module = "play-services-ads-lite")
        exclude(group = "com.google.android.ump", module = "user-messaging-platform")
        exclude(group = "androidx.privacysandbox.ads", module = "ads-adservices")
        exclude(group = "androidx.privacysandbox.ads", module = "ads-adservices-java")
    }
    // Lint and compiler configurations carry tool-private Kotlin/ASM APIs.
    // Apply application pins only to source compile/runtime/test graphs.
    fun isApplicationGraph(name: String) = name.endsWith("CompileClasspath") ||
        name.endsWith("RuntimeClasspath") || name.endsWith("CompileKlibraries") ||
        name.endsWith("DependenciesMetadata") ||
        name in setOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath")
    configurations.configureEach {
        if (isApplicationGraph(name)) {
            resolutionStrategy.eachDependency {
                auditedRuntimeVersions["${requested.group}:${requested.name}"]?.let { auditedVersion ->
                    useVersion(auditedVersion)
                    because("Transitive library kept on its newest stable release (checkLatestVersions)")
                }
            }
        }
    }
}

// Phase 10-0: bundletool (the copy AGP already resolves) for measuring per-device
// download sizes of an AAB. Takes everything as arguments and has no defaults
// for keys: it signs only with a keystore named in its arguments (tools/build-github-apks.sh
// passes the release one, since 11-8, to make the GitHub reference app):
//   ./gradlew measureBundleSizes -PbundletoolArgs="get-size total --apks=... --dimensions=ABI"
// Arguments are split on spaces; pass paths without spaces.
val bundletoolMeasure: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    bundletoolMeasure("com.android.tools.build:bundletool:1.18.3")
    // install-apks (11-8 --local-testing) uses Kotlin, which bundletool's POM does not bring in (Phase 10:
    // NoClassDefFoundError kotlin/jvm/internal/Intrinsics).
    bundletoolMeasure("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}")
}
tasks.register<JavaExec>("measureBundleSizes") {
    group = "verification"
    description = "Runs bundletool with -PbundletoolArgs (size baselines; the GitHub reference app via tools/build-github-apks.sh)."
    classpath = bundletoolMeasure
    mainClass.set("com.android.tools.build.bundletool.BundleToolMain")
    val raw = providers.gradleProperty("bundletoolArgs")
    argumentProviders.add(CommandLineArgumentProvider {
        raw.orNull?.trim()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }
            ?: throw GradleException("Pass -PbundletoolArgs=\"<bundletool command and flags>\"")
    })
}
