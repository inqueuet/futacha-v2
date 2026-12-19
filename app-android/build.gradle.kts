import org.gradle.api.tasks.Sync
import java.util.Properties
import groovy.json.JsonOutput

val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.isFile) {
        localPropertiesFile.inputStream().use(::load)
    }
}

fun signingProperty(name: String): String? =
    localProperties.getProperty(name)
        ?: providers.gradleProperty(name).orNull
        ?: providers.environmentVariable(name).orNull

// Gemini 12-07 r2 Low: an empty FUTACHA_RELEASE_STORE_FILE= is no keystore (it named the project folder).
val releaseSigningStoreFile = signingProperty("FUTACHA_RELEASE_STORE_FILE")?.takeIf { it.isNotBlank() }?.let { rootProject.file(it) }
val releaseSigningStorePassword = signingProperty("FUTACHA_RELEASE_STORE_PASSWORD")
val releaseSigningKeyAlias = signingProperty("FUTACHA_RELEASE_KEY_ALIAS")
val releaseSigningKeyPassword = signingProperty("FUTACHA_RELEASE_KEY_PASSWORD")
val hasReleaseSigningConfig = releaseSigningStoreFile != null &&
    !releaseSigningStorePassword.isNullOrBlank() &&
    !releaseSigningKeyAlias.isNullOrBlank() &&
    !releaseSigningKeyPassword.isNullOrBlank()
// Android Studio's "Generate Signed Bundle / reference app" passes the keystore as
// -Pandroid.injected.signing.*; AGP then signs the requested variant with it,
// overriding the build script's signingConfig (K4-1).
val hasInjectedSigningConfig = listOf(
    "android.injected.signing.store.file",
    "android.injected.signing.store.password",
    "android.injected.signing.key.alias",
    "android.injected.signing.key.password"
).all { !providers.gradleProperty(it).orNull.isNullOrBlank() }

// An unsigned release AAB can never be uploaded, so a scheduled release bundle
// fails before any task runs when signing is missing. Unsigned release APKs stay
// buildable because R8/verification runs use them; those only get a warning so a
// missing signing setup is never silent. The check reads the resolved task graph,
// so every spelling (bundle, build, bR, app-android:bundleRelease, ...) is covered
// (K4-2).
gradle.taskGraph.whenReady {
    if (hasReleaseSigningConfig || hasInjectedSigningConfig) return@whenReady
    val scheduledReleaseTasks = allTasks
        .filter { it.project == project }
        .map { it.name }
        .filter {
            it == "bundleRelease" || it == "signReleaseBundle" ||
                it == "packageRelease" || it == "assembleRelease"
        }
    if (scheduledReleaseTasks.isEmpty()) return@whenReady
    val message = "${project.path}: release signing is not configured (FUTACHA_RELEASE_STORE_FILE, " +
        "FUTACHA_RELEASE_STORE_PASSWORD, FUTACHA_RELEASE_KEY_ALIAS, FUTACHA_RELEASE_KEY_PASSWORD " +
        "in local.properties, Gradle properties or the environment, or Android Studio's " +
        "-Pandroid.injected.signing.* properties)."
    if ("bundleRelease" in scheduledReleaseTasks || "signReleaseBundle" in scheduledReleaseTasks) {
        throw GradleException("$message Refusing to build an unsigned release AAB.")
    }
    logger.warn("WARNING: $message The release APK will be unsigned.")
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.androidx.baselineprofile)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.detekt)
    id("futacha.detekt")
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.firebase.crashlytics) apply false
    id("futacha.android.base")
    // Phase 14 11-B3: the Compose Foundation selection guard (was registered here from buildSrc).
    id("futacha.compose.selection.guard")
    // Phase 14 11-B5: every packaged library's licence is an allowed one (the list: futacha.licenses).
    alias(libs.plugins.licensee)
    id("futacha.licenses")
}

baselineProfile {
    mergeIntoMain = true
    // The generated profiles are committed (src/main/generated/baselineProfiles).
    // Release builds package the committed files; regenerate them explicitly with
    // :app-android:generateBaselineProfile before a release (see
    // docs/archive/v2-phase9-result.md, 9-8).
    automaticGenerationDuringBuild = false
}

val hasGoogleServicesConfig = file("google-services.json").exists() ||
    file("src/debug/google-services.json").exists() ||
    file("src/release/google-services.json").exists()

if (hasGoogleServicesConfig) {
    apply(plugin = "com.google.gms.google-services")
    apply(plugin = "com.google.firebase.crashlytics")
}

// A shipping AAB without google-services.json silently loses Analytics,
// Crashlytics and Performance (14.9/268 went out that way). Debug builds and
// builds from the public source (-Pfutacha.allowReleaseWithoutFirebase=true) are not affected.
gradle.taskGraph.whenReady {
    if (hasGoogleServicesConfig) return@whenReady
    if (providers.gradleProperty("futacha.allowReleaseWithoutFirebase").orNull == "true") return@whenReady
    val releaseTasks = allTasks.filter { it.project == project }.map { it.name }
        .filter { it == "bundleRelease" || it == "assembleRelease" }
    if (releaseTasks.isNotEmpty()) {
        throw GradleException(
            "${project.path}: google-services.json is missing, so the release would ship without Firebase. " +
                "Put it in app-android/ (it is not in Git), or pass -Pfutacha.allowReleaseWithoutFirebase=true " +
                "for a build that is not for the store."
        )
    }
}

android {
    testOptions {
        unitTests {
            // Android Studio's Compose Preview task needs the compiled resources.
            isIncludeAndroidResources = true
        }
    }

    namespace = "com.valoser.futacha"
    buildToolsVersion = "37.0.0"
    ndkVersion = "30.0.16248370"

    externalNativeBuild {
        cmake {
            path = rootProject.file("shared/src/nativeInterop/CMakeLists.txt")
            version = "4.1.2"
        }
    }

    // 11-8: the GitHub reference app come from tools/build-github-apks.sh (one AAB per ABI, bundletool --mode=universal, so
    // :feature_ai is fused in). assembleRelease's ABI splits would leave the ONNX Runtime out, so they are gone.
    if (providers.gradleProperty("futacha.splitApks").isPresent) {
        throw GradleException("futacha.splitApks was removed in 11-8: build the GitHub reference app with tools/build-github-apks.sh")
    }
    // The reference app of a plain assembleRelease is the base alone: no ONNX Runtime, so the AI editors cannot run in it and
    // cannot fetch it either. It still builds (lint, size checks), but must not be mistaken for a GitHub reference app.
    gradle.taskGraph.whenReady {
        if (allTasks.any { it.project == project && it.name == "assembleRelease" }) {
            logger.warn(
                "WARNING: ${project.path}:assembleRelease builds the base reference app only, without the AI runtime (:feature_ai). " +
                    "Do not publish it: the GitHub reference app come from tools/build-github-apks.sh, the Play build from bundleRelease."
            )
        }
    }

    defaultConfig {
        applicationId = "com.valoser.futacha"
        minSdk = 26
        targetSdk = 37
        versionCode = 278
        versionName = "15.0"

        // H-5: the @HiltAndroidTest tests need HiltTestApplication, the others the real
        // FutachaApplication, and the runner fixes the Application for the whole run. So
        // -Pfutacha.hiltInstrumentation builds the test APK with HiltTestRunner and runs only
        // @HiltAndroidTest; a plain run keeps AndroidJUnitRunner and skips them.
        if (providers.gradleProperty("futacha.hiltInstrumentation").isPresent) {
            testInstrumentationRunner = "com.valoser.futacha.hilt.HiltTestRunner"
            testInstrumentationRunnerArguments["annotation"] = "dagger.hilt.android.testing.HiltAndroidTest"
        } else {
            testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
            testInstrumentationRunnerArguments["notAnnotation"] = "dagger.hilt.android.testing.HiltAndroidTest"
        }
        manifestPlaceholders["benchmarkFixtureEnabled"] = "false"
        // Audit 70: shipping builds do not look for the benchmark data at startup at all.
        buildConfigField("boolean", "BENCHMARK_FIXTURE_ENABLED", "false")
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DVOICEVOX_ROOT=${rootProject.file("build/voicevox").invariantSeparatorsPath}",
                    "-DOPENCV_SOURCE=${rootProject.file("build/android-tracking/opencv-5.1.0").invariantSeparatorsPath}",
                    "-DANDROID_STL=c++_static", "-DWITH_KLEIDICV=OFF", "-DWITH_CAROTENE=OFF"
                )
                targets += "futacha_native"
            }
        }
    }

    sourceSets.getByName("main").jniLibs.srcDir(rootProject.file("build/voicevox/android/jniLibs"))

    signingConfigs {
        if (hasReleaseSigningConfig) {
            create("release") {
                storeFile = releaseSigningStoreFile
                storePassword = releaseSigningStorePassword
                keyAlias = releaseSigningKeyAlias
                keyPassword = releaseSigningKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Phones only: x86/x86_64 left the release build (docs/archive/v2-migration-plan.md, decision 3).
            // Debug keeps every ABI so emulators run it.
            // -Pfutacha.abi=<one ABI>: a single-ABI AAB for that ABI's GitHub reference app (tools/build-github-apks.sh).
            val onlyAbi = providers.gradleProperty("futacha.abi").orNull
            ndk {
                abiFilters += onlyAbi?.let(::listOf) ?: listOf("arm64-v8a", "armeabi-v7a")
                // 2-2 #11: the AAB carries the native libraries' symbol tables (BUNDLE-METADATA), so Play can show the
                // function names of a native crash. They stay out of every reference app made from it.
                debugSymbolLevel = "SYMBOL_TABLE"
            }
            if (hasReleaseSigningConfig) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // 11-8: the ONNX Runtime (:ai-ort) is a Play feature module in release builds.
    dynamicFeatures += ":feature_ai"
    sourceSets.named("main") {
        // AGP 9.3 rejects Providers on the legacy SourceSet API.  This is a
        // fixed build-directory path; merge*Assets is explicitly wired to the
        // producer task below.
        assets.directories.add(rootProject.layout.buildDirectory.dir("android-tracking/licenses").get().asFile.absolutePath)
    }
    sourceSets.named("androidTest") {
        kotlin.directories.add(rootProject.file("shared/src/videoTestFixtures/kotlin").absolutePath)
        kotlin.directories.add(rootProject.file("shared/src/inferenceTestFixtures/kotlin").absolutePath)
        kotlin.directories.add(rootProject.file("shared/src/httpTestFixtures/kotlin").absolutePath)
        // 12-S1: the seeded compatibility databases (schema/<n>.sql, rows/<n>.sql) for the device's backup measurement.
        assets.directories.add(rootProject.file("shared/src/test/resources/compat-db").absolutePath)
    }
}

// B-7: the R8 mapping goes to Crashlytics only from a build signed for shipping - the release signing properties or
// Android Studio's "Generate Signed Bundle" (-Pandroid.injected.signing.*) with any keystore but the measuring one
// (build/measure-keystore/measure.jks, tools/dev/startup-time.sh). Benchmark builds never send one.
// -Pfutacha.uploadCrashlyticsMapping=true|false decides it explicitly.
// Gemini 12-07 Low: an empty -Pandroid.injected.signing.store.file= is no keystore.
val injectedSigningStore = providers.gradleProperty("android.injected.signing.store.file").orNull?.takeIf { it.isNotBlank() }
val uploadsCrashlyticsMapping: Boolean = when (providers.gradleProperty("futacha.uploadCrashlyticsMapping").orNull) {
    "true" -> true
    "false" -> false
    // Gemini 12-07 r2 Low: a keystore path alone (no passwords, so AGP does not sign with it) is not a shipping build.
    else -> when {
        injectedSigningStore != null && File(injectedSigningStore).name == "measure.jks" -> false
        hasInjectedSigningConfig -> true
        else -> hasReleaseSigningConfig
    }
}
android.buildTypes.configureEach {
    val upload = name == "release" && uploadsCrashlyticsMapping
    extensions.findByType(com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension::class.java)
        ?.mappingFileUploadEnabled = upload
}

val prepareAndroidTracking = tasks.register<Exec>("prepareAndroidTracking") {
    inputs.file(rootProject.file("tools/prepare-android-tracking.py"))
    outputs.dir(rootProject.layout.buildDirectory.dir("android-tracking/opencv-5.1.0"))
    outputs.dir(rootProject.layout.buildDirectory.dir("android-tracking/licenses"))
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3",
        rootProject.file("tools/prepare-android-tracking.py"))
}
// Every test under tools/tests, not only the symbol packaging's: the tests of the golden compare, the VOICEVOX
// preparation, the release and identifier checks and the dev scripts were run by nothing (Phase 11 audit), so a later
// edit could undo their fixes with the gate still green. The public source has only the symbol test, which is all
// this finds there. A test that needs something this machine lacks (Pillow, bash) skips itself.
val testNativeSymbolPackaging = tasks.register<Exec>("testNativeSymbolPackaging") {
    group = "verification"
    // The scripts the tests run are inputs too (tools/dev, tools/*.py): with only the tests counted, an edit of a script
    // left this "up to date" and its tests unrun.
    inputs.dir(rootProject.file("tools")).withPathSensitivity(PathSensitivity.RELATIVE)
    // test_ci_workflow.py reads the CI workflow and every module's test folder.
    inputs.dir(rootProject.file(".github")).withPathSensitivity(PathSensitivity.RELATIVE)
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3",
        "-m", "unittest", "discover", "-s", rootProject.file("tools/tests"), "-p", "test_*.py", "-v")
}
tasks.matching { it.name == "testDebugUnitTest" }.configureEach { dependsOn(testNativeSymbolPackaging) }
// Konsist reads the whole project; with the Phase 14 readability splits the architecture tests ran out of Gradle's default
// 512 MB worker heap (2026-12-12). Same value as the shared module's tests.
tasks.withType<Test>().configureEach { maxHeapSize = "2g" }
// The architecture tests read source text Gradle did not count as an input: the device tests and the shared module's
// tests are compiled by nothing this task depends on, so a change there left the rules "up to date" and unrun (14-F:
// a rule checked against an old test file passed because it never ran). Every folder a rule reads is an input.
// The rules read every module's sources (ProductionCode, the watch's and the wearable core's tests), CLAUDE.md and the table
// of its rules' checks (RuleCheckTableArchitectureTest), so all of them are inputs: a table edited alone was "up to date".
tasks.matching { it.name == "testDebugUnitTest" }.configureEach {
    rootDir.listFiles().orEmpty().filter { File(it, "build.gradle.kts").isFile && File(it, "src").isDirectory }.sortedBy { it.name }
        .forEach { module ->
            inputs.dir(File(module, "src")).withPropertyName("architectureSources-" + module.name)
                .withPathSensitivity(PathSensitivity.RELATIVE)
        }
    // The build files too (DeviceTestClasspathArchitectureTest reads which classpath each library goes on).
    (rootDir.listFiles().orEmpty().map { File(it, "build.gradle.kts") }.filter { it.isFile } + File(rootDir, "build.gradle.kts"))
        .sortedBy { it.path }
        .forEach { file ->
            inputs.file(file).withPropertyName("architectureBuildFile-" + file.parentFile.name)
                .withPathSensitivity(PathSensitivity.RELATIVE)
        }
    listOf("CLAUDE.md", "docs/claude-md-rule-checks.md", "docs/feature-guarantees.md").forEach { path ->
        inputs.file(rootProject.file(path)).withPropertyName("architectureRules-" + path.replace('/', '-'))
            .withPathSensitivity(PathSensitivity.RELATIVE)
    }
}
tasks.matching { it.name.startsWith("configureCMake") || it.name == "preBuild" }.configureEach {
    dependsOn(prepareAndroidTracking)
}

val prepareAndroidVoicevox by tasks.registering(Exec::class) {
    inputs.file(rootProject.file("tools/prepare-voicevox.py"))
    // The NDK here only supplies libc++_shared.so for the prebuilt VOICEVOX core (same NDK as the app).
    inputs.property("ndkVersion", "30.0.16248370")
    outputs.dir(rootProject.layout.buildDirectory.dir("voicevox/android/jniLibs"))
    outputs.file(rootProject.layout.buildDirectory.file("voicevox/include/voicevox_core.h"))
    val sdk = localProperties.getProperty("sdk.dir") ?: System.getenv("ANDROID_SDK_ROOT")
        ?: System.getenv("ANDROID_HOME") ?: "${System.getProperty("user.home")}/Library/Android/sdk"
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3",
        rootProject.file("tools/prepare-voicevox.py"), "--android", "--ndk", "$sdk/ndk/30.0.16248370")
}
tasks.matching { it.name.startsWith("configureCMake") || it.name == "preBuild" || it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(prepareAndroidVoicevox)
}

// AGP's SYMBOL_TABLE extraction also copies stripped third-party binaries.
// Remove only copies without private/debug symbols, keeping a complete archive.
// Finalize the producer's own outputs so Gradle tracks the actual packaged data.
tasks.matching { it.name == "extractReleaseNativeSymbolTables" }.configureEach {
    val optimizer = rootProject.file("tools/optimize-android-symbols.py")
    val archive = layout.buildDirectory.file("outputs/native-symbols/release/all-native-symbols.zip")
    inputs.file(optimizer)
    outputs.file(archive)
    // Captured here: the configuration cache cannot serialize the Project behind `providers`.
    val providerFactory = providers
    doLast {
        val directories = outputs.files.files.filter { it.isDirectory }
        check(directories.size == 1) { "Expected one native symbol directory: $directories" }
        val inputList = temporaryDir.resolve("symbol-inputs.json")
        inputList.writeText(JsonOutput.toJson(directories.map { it.absolutePath }), Charsets.UTF_8)
        val result = providerFactory.exec {
            commandLine(if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3",
                optimizer, "--inputs", inputList, "--output", directories.single(),
                "--archive", archive.get().asFile)
        }
        logger.lifecycle(result.standardOutput.asText.get().trim())
        result.result.get().assertNormalExitValue()
    }
}

// This run's release outputs, for verifyReleaseKeptResources: set from the variant API below, so the check gets what
// the packaging tasks made in this build (and depends on them), never a file an earlier build left in the folder.
val releaseApkFolder = objects.directoryProperty()
val releaseBundleFile = objects.fileProperty()

androidComponents {
    onVariants(selector().all()) { variant ->
        if (variant.name == "release") {
            releaseApkFolder.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.reference app))
            // The AAB only when it can be signed (an unsigned release AAB is refused).
            if (hasReleaseSigningConfig || hasInjectedSigningConfig) {
                releaseBundleFile.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.BUNDLE))
            }
        }
        if (variant.name == "benchmarkRelease") {
            // 12-1: the smoke journeys' extra receivers. The Baseline Profile plugin makes this build type itself, and
            // its src/benchmarkRelease directory is not picked up on its own, so it is added here, to this variant only.
            variant.sources.kotlin?.addStaticSourceDirectory("src/benchmarkRelease/java")
            variant.sources.manifests.addStaticManifestFile("src/benchmarkRelease/AndroidManifest.xml")
        }
        if (variant.name == "nonMinifiedRelease" || variant.name == "benchmarkRelease") {
            variant.manifestPlaceholders.put("benchmarkFixtureEnabled", "true")
            variant.buildConfigFields?.put(
                "BENCHMARK_FIXTURE_ENABLED",
                com.android.build.api.variant.BuildConfigField("boolean", "true", null)
            )
        }
        // KSP 2.3.14 does not hook AGP 9's built-in Kotlin: kspXxxKotlin got no sources and an
        // empty processor classpath, so Hilt generated nothing. Wire both here (see below).
        (listOf(variant) + variant.nestedComponents).forEach { component ->
            val taskName = "ksp${component.name.replaceFirstChar(Char::uppercase)}Kotlin"
            // Phase 14 11-B3: the static (hand-written) source folders, as in :shared (`all` holds KSP's own output).
            val roots = listOfNotNull(component.sources.java?.static, component.sources.kotlin?.static)
            tasks.withType<com.google.devtools.ksp.gradle.KspAATask>()
                .matching { it.name == taskName }
                .configureEach { roots.forEach { kspConfig.sourceRoots.from(it) } }
        }
    }
}

// The other half of the KSP wiring above: `ksp` feeds the app variants, `kspAndroidTest` the
// instrumented tests and `kspTest` the unit tests (KSP's usual configuration names).
val kspAndroidTest = configurations.maybeCreate("kspAndroidTest")
val kspTest = configurations.maybeCreate("kspTest")
configurations.matching { it.name.startsWith("ksp") && it.name.endsWith("KotlinProcessorClasspath") }.configureEach {
    extendsFrom(
        when {
            name.contains("AndroidTest") -> kspAndroidTest
            name.contains("UnitTest") -> kspTest
            else -> configurations.getByName("ksp")
        }
    )
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    dependsOn(prepareAndroidTracking)
}

// Lint model and analysis tasks read the asset source set directly instead of
// going through merge*Assets, so every Debug/Release/Vital lint task needs the producer.
tasks.matching {
    it.name.contains("lint", ignoreCase = true)
}.configureEach {
    dependsOn(prepareAndroidTracking)
}

// Android Studio redirects every reference app-producing project to one directory. Preserve
// the target reference app before the instrumentation APK replaces the shared metadata,
// then point only the target listing back to that preserved copy.
val injectedApkLocation = providers.gradleProperty("android.injected.apk.location")
if (injectedApkLocation.isPresent) {
    val injectedNonMinifiedReleaseDirectory = injectedApkLocation.map {
        rootProject.file(it).resolve("nonMinifiedRelease")
    }
    val preservedTargetApkDirectory =
        layout.buildDirectory.dir("intermediates/baseline_profile_target_apk/nonMinifiedRelease")
    val packageNonMinifiedRelease = tasks.matching { it.name == "packageNonMinifiedRelease" }
    packageNonMinifiedRelease.configureEach {
        outputs.upToDateWhen { false }
    }
    val preserveNonMinifiedReleaseTargetApk by tasks.registering {
        dependsOn(packageNonMinifiedRelease)
        outputs.dir(preservedTargetApkDirectory)
        outputs.upToDateWhen { false }
        // Only runs from Android Studio's baseline-profile flow; `sync` here is the Project's.
        notCompatibleWithConfigurationCache("Uses Project.sync in its action")
        doLast {
            sync {
                from(injectedNonMinifiedReleaseDirectory)
                into(preservedTargetApkDirectory)
            }
        }
    }
    tasks.matching { it.name == "createNonMinifiedReleaseApkListingFileRedirect" }.configureEach {
        dependsOn(
            preserveNonMinifiedReleaseTargetApk,
            ":baselineprofile:packageNonMinifiedRelease",
        )
        inputs.file(preservedTargetApkDirectory.map { it.file("output-metadata.json") })
        outputs.upToDateWhen { false }
        doLast {
            outputs.files.singleFile.writeText(
                "#- File Locator -\n" +
                    "listingFile=${preservedTargetApkDirectory.get().file("output-metadata.json").asFile.absolutePath}\n"
            )
        }
    }
}

dependencies {

    constraints {
        implementation(libs.androidx.compose.foundation.guarded) {
            because("ComposeSelectionGuardFactory patches two verified 1.13.1 call sites; review before upgrading")
        }
    }

    implementation(project(":shared"))
    // 11-8: release builds get the ONNX Runtime from :feature_ai. Debug keeps it in the base too (installDebug and the
    // connected tests install only the base reference app). Benchmark builds take it from :feature_ai as release does: a second
    // copy in the base clashes with the feature's in R8 (11-12), and no benchmark journey runs the AI.
    debugImplementation(project(":ai-ort"))

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.kotlinx.coroutines.core)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.material)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.lifecycle.common)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.ui.text)
    implementation(libs.androidx.compose.ui.unit)
    implementation(libs.androidx.compose.ui.geometry)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.play.services.wearable)
    implementation(libs.play.services.tasks)
    implementation(libs.google.play.app.update)
    implementation(libs.google.play.app.update.ktx)
    // 11-8: fetching :feature_ai (the ONNX Runtime) from Play when the AI editors need it.
    implementation(libs.google.play.feature.delivery)
    implementation(libs.androidx.profileinstaller)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.analytics)
    implementation(libs.firebase.crashlytics)
    implementation(libs.firebase.performance)
    testImplementation(testFixtures(project(":core-wearable")))
    // SplitPreferences, compared with the real SharedPreferences on a device (PreferencesCommitInstrumentedTest).
    androidTestImplementation(testFixtures(project(":core-wearable")))
    testImplementation(libs.junit)
    testImplementation(libs.konsist)
    // DataMap (the watch alert message) needs the Android runtime (Phase 14, 3-5).
    testImplementation(libs.robolectric)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.kotlinxCoroutines.get()}")
    testImplementation(libs.androidx.navigationevent)
    testImplementation(libs.okhttp.mockwebserver3)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    ksp(libs.kotlin.metadata.jvm)
    annotationProcessor(libs.kotlin.metadata.jvm)
    androidTestImplementation(libs.hilt.android.testing)
    androidTestImplementation(libs.androidx.work.testing)
    // 12-S0: RoomPragmaInstrumentedTest builds Room databases over the probe (shared keeps Room as implementation).
    androidTestImplementation(libs.androidx.room.runtime)
    add("kspAndroidTest", libs.hilt.compiler)
    add("kspAndroidTest", libs.kotlin.metadata.jvm)
    androidTestAnnotationProcessor(libs.kotlin.metadata.jvm)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.kotlin.test)
    androidTestImplementation(libs.androidx.navigationevent)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.monitor)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.androidx.exifinterface)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.compose.ui.test)
    androidTestImplementation(libs.androidx.media3.exoplayer)
    androidTestImplementation(libs.androidx.media3.common)
    androidTestImplementation(libs.androidx.media3.datasource)
    androidTestImplementation(libs.coil3.compose)
    androidTestImplementation(libs.coil3.core)
    androidTestImplementation(libs.coil3.network.okhttp)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    baselineProfile(project(":baselineprofile"))
}

// Benchmark builds only: names the composables in Perfetto traces. Never in a shipping variant.
// The Baseline Profile plugin creates this configuration late, so add to it when it appears.
configurations.matching { it.name == "benchmarkReleaseImplementation" }.configureEach {
    dependencies.add(project.dependencies.platform(libs.androidx.compose.bom.get()))
    dependencies.add(project.dependencies.create("androidx.compose.runtime:runtime-tracing"))
}

// Phase 12, 12-11: the field-name test writes the names of every recorded serializer here; verifyIdentifiers compares
// them with quality/identifiers/fields.txt.
tasks.withType<Test>().configureEach {
    if (name == "testDebugUnitTest") {
        val fieldsOut = layout.buildDirectory.file("identifiers/fields.txt")
        outputs.file(fieldsOut)
        inputs.file(rootProject.file("quality/identifiers/serializers.txt"))
        systemProperty("futacha.serialFieldsOut", fieldsOut.get().asFile.absolutePath)
    }
}

// The release APK and AAB keep every resource this module keeps for use by name (res/raw/keep.xml): resource shrinking
// cannot see those uses, and the 15.0 release dropped the Data Layer capability, so the watch never found the phone.
// Only a release build shows it; the nightly gate runs this (tools/dev/release-kept-resources.py), and so does a build
// of the AABs for the store (with signing, it builds and checks the AAB as well).
val verifyReleaseKeptResources by tasks.registering(Exec::class) {
    group = "verification"
    description = "Checks the release APK and AAB still have every resource kept for use by name."
    val canSign = hasReleaseSigningConfig || hasInjectedSigningConfig
    val aapt2 = androidComponents.sdkComponents.sdkDirectory.map { it.file("build-tools/${android.buildToolsVersion}/aapt2") }
    val moduleDir = layout.projectDirectory
    val script = rootProject.file("tools/dev/release-kept-resources.py")
    val apkFolder = releaseApkFolder
    val bundleFile = releaseBundleFile
    inputs.file(script)
    // The providers carry their tasks: packageRelease, and with signing the AAB's.
    inputs.dir(apkFolder)
    if (canSign) inputs.file(bundleFile)
    doFirst {
        // The reference app come from the packaging task's own list (output-metadata.json); a form not built is said, not skipped.
        val forms = if (canSign) listOf(bundleFile.get().asFile.absolutePath)
            else listOf("--unchecked", "AAB: no release signing, so no AAB was built")
        commandLine(listOf("python3", "-I", script.absolutePath, "--aapt2", aapt2.get().asFile.absolutePath,
            "--module", moduleDir.asFile.absolutePath, "--variant", "release",
            "--apk-dir", apkFolder.get().asFile.absolutePath) + forms)
    }
}
