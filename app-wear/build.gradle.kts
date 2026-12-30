import java.util.Properties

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

val releaseSigningStoreFile = signingProperty("FUTACHA_RELEASE_STORE_FILE")?.let { rootProject.file(it) }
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
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.detekt)
    id("futacha.detekt")
    id("futacha.android.base")
    id("futacha.compose.node.count.fix")
    // Phase 14 11-B5: every packaged library's licence is an allowed one (the list: futacha.licenses).
    alias(libs.plugins.licensee)
    id("futacha.licenses")
}

android {
    // The shared library's bundled files (licences, tutorial image) are read only by the phone app
    // through SharedResourceFiles; the watch never installs that reader, so keep them out of its reference app.
    androidResources { ignoreAssetsPatterns += "<dir>futacha-shared" }
    namespace = "com.valoser.futacha.wear"
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.valoser.futacha"
        minSdk = 30 // Wear OS 3 (Phase 9, 9-1); the phone stays at 26
        targetSdk = 37
        // Gemini 12-07 M-13: above Phase 7's built 100_000_038, as the watch app changed in Phase 13 too;
        // 100_000_040 with versionName 15.0 (audit 2026-12-08 S16-05).
        // 100_000_041: Phase 14 changes the watch's code (stage 4, 11-S2), so its versionCode goes up (design 11-2, 6).
        // 100_000_042: the owner had both bundles rebuilt with the versionCodes one up (2026-12-13).
        // 100_000_043: both bundles one up again (2026-12-18); 100_000_044 on 2026-12-19; 100_000_045 with 15.1;
        // 100_000_046 with 15.2; 100_000_047 with 15.3; 100_000_048 with 15.4; 100_000_049 with 15.5;
        // 100_000_050 with 15.6; 100_000_051 with 15.7.
        versionCode = 100_000_051
        versionName = "15.7"
    }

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

    testOptions {
        unitTests {
            // Robolectric reads the merged resources (store and listener tests, Phase 5 P5-0).
            isIncludeAndroidResources = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Watches are arm only; Debug keeps every ABI for emulators (docs/archive/v2-phase3-plan.md, decision 2).
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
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
    }

}

dependencies {
    implementation(project(":core-wearable"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.runtime)
    constraints {
        implementation(libs.androidx.compose.runtime.guarded) {
            because("ComposeNodeCountFixFactory puts a fix into the verified 1.13.1 runtime; review before upgrading")
        }
    }
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.text)
    implementation(libs.androidx.compose.ui.unit)
    implementation(libs.androidx.wear.compose.foundation)
    implementation(libs.androidx.wear.compose.material3)
    implementation(libs.androidx.wear.compose.navigation)
    implementation(libs.androidx.wear.remote.interactions)
    implementation(libs.androidx.wear.phone.interactions)
    implementation(libs.androidx.wear.tiles)
    implementation(libs.androidx.wear.tiles.tooling.preview)
    implementation(libs.androidx.wear.protolayout)
    implementation(libs.androidx.wear.protolayout.material3)
    implementation(libs.play.services.wearable)
    implementation(libs.play.services.tasks)
    implementation(libs.androidx.wear.ongoing)
    implementation(libs.androidx.wear.watchface.complications.data.source.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    ksp(libs.kotlin.metadata.jvm)
    annotationProcessor(libs.kotlin.metadata.jvm)

    testImplementation(libs.junit)
    // The fakes of core-wearable (a SharedPreferences that keeps memory and disk apart, the notification system).
    testImplementation(testFixtures(project(":core-wearable")))
    testImplementation(libs.robolectric)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.kotlinxCoroutines.get()}")
    testImplementation(libs.androidx.test.core)
    // Phase 14 stage 1 (design 3-1): the watch's screens as pictures, as in shared.
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // An app's unit tests read its merged debug manifest, so the test activity comes in as app-android has it.
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    debugImplementation(libs.androidx.wear.compose.ui.tooling)
    debugImplementation(libs.androidx.wear.tiles.renderer)
    debugImplementation(libs.androidx.wear.tiles.tooling)
}

// Phase 14 stage 1 (design 3-1): -Pfutacha.screenshots=record writes the watch's baselines (app-wear/src/test/screenshots),
// =verify compares with them; without it the screenshot tests draw and write nothing (same switch as shared).
val screenshots = providers.gradleProperty("futacha.screenshots").orElse("off")
tasks.withType<Test>().matching { it.name == "testDebugUnitTest" }.configureEach {
    inputs.property("futacha.screenshots", screenshots)
    when (screenshots.get()) {
        "record" -> systemProperty("roborazzi.test.record", "true")
        "verify" -> systemProperty("roborazzi.test.verify", "true")
        "off" -> Unit
        else -> throw GradleException("futacha.screenshots is record, verify or off")
    }
    if (screenshots.get() != "off") outputs.upToDateWhen { false }
}

// KSP 2.3.14 does not hook AGP 9's built-in Kotlin (same wiring as app-android): give each
// KSP task its component's sources, and its processor classpath the usual ksp* configurations.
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
// This run's release outputs, for verifyReleaseKeptResources: set from the variant API below, so the check gets what
// the packaging tasks made in this build (and depends on them), never a file an earlier build left in the folder.
val releaseApkFolder = objects.directoryProperty()
val releaseBundleFile = objects.fileProperty()

androidComponents {
    onVariants(selector().all()) { variant ->
        if (variant.name == "release") {
            releaseApkFolder.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK))
            // The AAB only when it can be signed (an unsigned release AAB is refused).
            if (hasReleaseSigningConfig || hasInjectedSigningConfig) {
                releaseBundleFile.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.BUNDLE))
            }
        }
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

// Phase 12, 12-11: the field-name test writes the names of every recorded serializer here; verifyIdentifiers compares
// them with quality/identifiers/fields-wear.txt.
tasks.withType<Test>().configureEach {
    if (name == "testDebugUnitTest") {
        val fieldsOut = layout.buildDirectory.file("identifiers/fields-wear.txt")
        outputs.file(fieldsOut)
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
