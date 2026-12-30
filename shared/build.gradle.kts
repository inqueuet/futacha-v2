import java.security.MessageDigest

// An ordinary Android library (Phase 2, docs/archive/v2-phase2-plan.md): sources in src/main, tests in src/test.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.detekt)
    id("futacha.detekt")
    id("futacha.android.base")
    id("futacha.compose.node.count.fix")
}

android {
    namespace = "com.valoser.futacha.shared"
    defaultConfig {
        minSdk = 26
    }
    sourceSets {
        getByName("test") {
            // Identical small synthetic videos for the common and Android codec tests.
            kotlin.directories += "src/videoTestFixtures/kotlin"
            // Phase 10: the stack-independent HTTP fake (FakeHttp, BothStacksTest), shared with app-android androidTest.
            kotlin.directories += "src/httpTestFixtures/kotlin"
            // What Compose tests share (letTimePass, PlannedFailures), with app-android androidTest.
            kotlin.directories += "src/composeTestFixtures/kotlin"
        }
    }
    testOptions {
        unitTests {
            // Android's stub Log methods otherwise throw instead of returning defaults.
            isReturnDefaultValues = true
            // Robolectric reads the merged resources.
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    ksp(libs.kotlin.metadata.jvm)
    // The watch protocol and the AI deep link (Phase 3); the phone code keeps using them as before.
    api(project(":core-wearable"))
    // Compose comes from the AndroidX BOM; the JetBrains Compose artifacts this replaced resolved to the same
    // AndroidX versions (build/phase2-c dependency comparison).
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.runtime.saveable)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.text)
    implementation(libs.androidx.compose.ui.unit)
    implementation(libs.androidx.compose.ui.geometry)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.animation.core)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugRuntimeOnly(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.lifecycle.common)
    implementation(libs.androidx.lifecycle.runtime.compose)
    // The Activity's app-wide ViewModel (11-4 (a)).
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    // The app's started state for the image memory sampler (audit 66); already on the app's runtime classpath.
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.guava)
    implementation(libs.kotlinx.datetime)
    implementation(libs.coil3.compose)
    implementation(libs.coil3.core)
    implementation(libs.coil3.compose.core)
    implementation(libs.coil3.network.core)
    implementation(libs.okio)
    implementation(libs.coil3.network.okhttp)
    implementation(libs.androidx.datastore.preferences)
    // 12-S0 (design 8-1): Room on the hand-wired KSP below. No Room Gradle plugin: its tasks would not attach to the
    // KspAATask wiring; the schema JSON goes to shared/schemas through the KSP argument instead.
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.core.ktx)
    // Align Coil's transitive EXIF decoder with instrumentation.
    implementation(libs.androidx.exifinterface)
    implementation(libs.okhttp)
    implementation(libs.okhttp.coroutines)
    implementation(libs.reorderable)
    implementation(libs.guava)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.biometric)
    // Fix delayed Android back-animation callbacks after input removal/disposal.
    // Navigation Event's atomic-group constraints also align its Compose artifact.
    implementation(libs.androidx.navigationevent)
    // 11-4 (b): the futacha mode's NavDisplay, with per-destination saved state and ViewModels.
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.database)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.documentfile)
    implementation(libs.coil3.video)
    implementation(libs.coil3.gif)
    // ふたちゃ's image viewer: pinch/double-tap zoom with sub-sampled tiles for large images (2026-12-09).
    implementation(libs.telephoto.zoomable.image.coil3)
    // Coil/ImageDecoder does not decode APNG. The compatibility mode
    // must keep the sample client's APNG support on API 26+.
    implementation(libs.penfeizhou.animation.apng)
    // Android 26/27 do not have ImageDecoder's animated-WebP
    // support; the reference client decodes those frames too.
    implementation(libs.penfeizhou.animation.awebp)
    implementation(libs.penfeizhou.animation.core)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.analytics)
    implementation(libs.firebase.common)
    implementation(libs.firebase.performance)
    implementation(libs.firebase.crashlytics)
    implementation(libs.mlkit.genai.summarization)
    implementation(libs.mlkit.genai.prompt)
    implementation(libs.mlkit.common)
    implementation(libs.mlkit.genai.common)
    implementation(libs.google.play.billing)
    implementation(libs.google.play.billing.ktx)

    constraints {
        // Keep what the JetBrains Compose artifacts resolved to before the switch: Coil still pulls some of them in
        // (they redirect to AndroidX on Android), and their material3 had raised graphics-shapes.
        val cmp = libs.versions.composeMultiplatform.get()
        listOf(
            "runtime:runtime", "runtime:runtime-saveable", "ui:ui", "ui:ui-geometry", "ui:ui-graphics", "ui:ui-text",
            "ui:ui-unit", "ui:ui-util", "animation:animation", "animation:animation-core", "foundation:foundation",
            "foundation:foundation-layout"
        ).forEach { implementation("org.jetbrains.compose.$it:$cmp") }
        implementation(libs.androidx.graphics.shapes)
    }

    testImplementation(testFixtures(project(":core-wearable")))
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotest.property)
    testImplementation(libs.kotlin.test.junit)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.kotlinxCoroutines.get()}")
    testImplementation(libs.kotlinx.io.core)
    testImplementation(libs.okhttp.mockwebserver3)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.junit)
    // Compose UI tests on Robolectric.
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.compose.ui.test.manifest)
}

val validateAiActionCatalog by tasks.registering {
    val commonCommandFile = rootProject.layout.projectDirectory.file("core-wearable/src/main/kotlin/ai/FutachaAiCommand.kt")
    val androidFunctionsFile = rootProject.layout.projectDirectory.file("app-android/src/main/assets/futacha_app_functions.xml")
    val androidAppFunctionServiceFile = rootProject.layout.projectDirectory.file("app-android/src/main/java/com/valoser/futacha/FutachaAppFunctionService.kt")
    val androidManifestFile = rootProject.layout.projectDirectory.file("app-android/src/main/AndroidManifest.xml")
    val androidHelpFile = rootProject.layout.projectDirectory.file("docs/help/help-android.html")

    inputs.file(commonCommandFile)
    inputs.file(androidFunctionsFile)
    inputs.file(androidAppFunctionServiceFile)
    inputs.file(androidManifestFile)
    if (androidHelpFile.asFile.isFile) inputs.file(androidHelpFile)

    doLast {
        fun parseCommonIds(): List<String> {
            return Regex("""^\s*\w+\("([^"]+)",""", RegexOption.MULTILINE)
                .findAll(commonCommandFile.asFile.readText())
                .map { it.groupValues[1] }
                .toList()
        }

        fun parseCommonConfirmIds(): List<String> {
            return Regex("""^\s*\w+\("([^"]+)",\s*"[^"]+",\s*FutachaAiCommandRisk\.Confirm\)""", RegexOption.MULTILINE)
                .findAll(commonCommandFile.asFile.readText())
                .map { it.groupValues[1] }
                .toList()
        }

        fun parseAndroidIds(): List<String> {
            return Regex("""<id>([^<]+)</id>""")
                .findAll(androidFunctionsFile.asFile.readText())
                .map { it.groupValues[1] }
                .toList()
        }

        fun parseAndroidFunctionBlocks(): List<String> {
            return Regex("""<appfunction>(.*?)</appfunction>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(androidFunctionsFile.asFile.readText())
                .map { it.groupValues[1] }
                .toList()
        }

        fun requireAndroidFunctionSchemaNamesMatchIds() {
            parseAndroidFunctionBlocks().forEachIndexed { index, block ->
                val id = Regex("""<id>([^<]+)</id>""")
                    .find(block)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?: error("Missing Android AppFunction id at index $index")
                val schemaName = Regex("""<schemaName>([^<]+)</schemaName>""")
                    .find(block)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?: error("Missing Android AppFunction schemaName for $id")
                require(schemaName == id) {
                    "Android AppFunction schemaName must match id for $id, found $schemaName"
                }
            }
        }

        fun requireAndroidAppFunctionServiceDoesNotEchoDeepLinks() {
            val source = androidAppFunctionServiceFile.asFile.readText()
            // A call or a reference handed on (FutachaAiCommandBridge::enqueue): either way the bridge queues it.
            require(Regex("""FutachaAiCommandBridge(?:\.|::)enqueue\b""").containsMatchIn(source)) {
                "Android AppFunctionService must enqueue AI commands through FutachaAiCommandBridge"
            }
            require("""setPropertyString("deepLink"""" !in source) {
                "Android AppFunctionService must not echo deep links in AppFunction results"
            }
            require("getPropertyLongArray" in source && "getPropertyDoubleArray" in source && "getPropertyBooleanArray" in source) {
                "Android AppFunctionService must accept scalar string, number, and boolean parameters"
            }
        }

        fun requireAndroidManifestDeclaresAiEntrypoints() {
            val source = androidManifestFile.asFile.readText()
            require("""android:name=".FutachaAppFunctionService"""" in source) {
                "Android manifest must declare FutachaAppFunctionService"
            }
            require("""android.permission.BIND_APP_FUNCTION_SERVICE""" in source) {
                "Android AppFunctionService must require BIND_APP_FUNCTION_SERVICE"
            }
            require("""android:name="android.app.appfunctions"""" in source &&
                """android:value="futacha_app_functions.xml"""" in source
            ) {
                "Android manifest must link AppFunction service to futacha_app_functions.xml"
            }
            require("""android.app.appfunctions.AppFunctionService""" in source) {
                "Android AppFunctionService intent action is missing"
            }
            require("""android:scheme="futacha"""" in source && """android:host="ai"""" in source) {
                "Android manifest must declare futacha://ai deep link entrypoint"
            }
        }

        fun requireHelpDoesNotExposeInternalMvpCounts() {
            val forbidden = Regex("""(?:50|10)\s*(?:件|つ|個)""")
            val privateHelpFiles = listOf(androidHelpFile).filter { it.asFile.isFile }
            privateHelpFiles.forEach { file ->
                val match = forbidden.find(file.asFile.readText())
                require(match == null) {
                    "Help must not expose internal AI MVP counts in ${file.asFile.name}: ${match?.value}"
                }
            }
        }

        fun requireSameCatalog(name: String, expected: List<String>, actual: List<String>) {
            require(actual == expected) {
                val missing = expected.toSet() - actual.toSet()
                val extra = actual.toSet() - expected.toSet()
                buildString {
                    append("AI action catalog mismatch in ")
                    append(name)
                    append(". expected=")
                    append(expected.size)
                    append(", actual=")
                    append(actual.size)
                    if (missing.isNotEmpty()) append(", missing=").append(missing.sorted())
                    if (extra.isNotEmpty()) append(", extra=").append(extra.sorted())
                    if (missing.isEmpty() && extra.isEmpty()) {
                        append(", action ids are the same but order differs")
                    }
                }
            }
        }

        fun requireSameSet(name: String, expected: List<String>, actual: List<String>) {
            val missing = expected.toSet() - actual.toSet()
            val extra = actual.toSet() - expected.toSet()
            require(missing.isEmpty() && extra.isEmpty()) {
                buildString {
                    append("AI action catalog mismatch in ")
                    append(name)
                    append(". expected=")
                    append(expected.size)
                    append(", actual=")
                    append(actual.size)
                    if (missing.isNotEmpty()) append(", missing=").append(missing.sorted())
                    if (extra.isNotEmpty()) append(", extra=").append(extra.sorted())
                }
            }
        }

        val commonIds = parseCommonIds()
        require(commonIds.size >= 50) {
            "Expected at least 50 Futacha AI actions in shared/src/main, found ${commonIds.size}"
        }
        requireSameCatalog("Android AppFunctions XML", commonIds, parseAndroidIds())
        requireAndroidFunctionSchemaNamesMatchIds()
        requireAndroidAppFunctionServiceDoesNotEchoDeepLinks()
        requireAndroidManifestDeclaresAiEntrypoints()
        requireHelpDoesNotExposeInternalMvpCounts()
    }
}

tasks.named("check") {
    dependsOn(validateAiActionCatalog)
}

// Compose compiler stability reports, only when asked for:
// ./gradlew :shared:compileAndroidMain -PcomposeReports=true
if (providers.gradleProperty("composeReports").orNull == "true") {
    composeCompiler {
        reportsDestination = layout.buildDirectory.dir("compose_compiler")
        metricsDestination = layout.buildDirectory.dir("compose_compiler")
    }
}

// 12-S0: Room writes each database version's schema here; the JSON files are committed.
ksp {
    arg("room.schemaLocation", file("schemas").path)
    // Java, as the app module's Hilt output: the hand-wired KSP's generated Kotlin directory does not reach AGP 9's built-in Kotlin
    // compile (RoomProbeDatabase_Impl.kt was generated but never compiled: "RoomProbeDatabase_Impl does not exist").
    arg("room.generateKotlin", "false")
}
// Every variant's Room processor reads and writes the same schema JSON, and two at once broke it (kspRelease read the
// file kspDebug was writing: "Expected start of the object '{', but had 'EOF'"). One KSP task of this module at a time.
abstract class RoomSchemaLock : BuildService<BuildServiceParameters.None>
val roomSchemaLock = gradle.sharedServices.registerIfAbsent("sharedRoomSchemaLock", RoomSchemaLock::class) {
    maxParallelUsages.set(1)
}
tasks.withType<com.google.devtools.ksp.gradle.KspAATask>().configureEach { usesService(roomSchemaLock) }

// The unit tests ran in Gradle's default 512 MB worker heap; with 12-S7's on-table classes the statement-log run ran out of
// it in CompatUpsPickerReviewTest's large JPEG (2026-12-07). The statement-log
// tasks copy this value from testDebugUnitTest.
tasks.withType<Test>().configureEach { maxHeapSize = "2g" }
// The test JVM (JBR 21.0.10) crashed twice (2026-12-18 23:30 and 12-19 12:32, SIGSEGV in C2's Node::uncast while inlining
// the method handles of Robolectric's SQLiteDatabase.rawQuery / execSQL), ending a statement-log run part way. Those
// wrappers stay out of C2 in every test JVM: they only hand the call to Robolectric, and the crash is the JVM's, not
// the code's (a per-site guard, recorded in docs/audit-evaluation-and-plan-2026-12-15.md, stage 16).
tasks.withType<Test>().configureEach {
    jvmArgs("-XX:CompileCommand=quiet", "-XX:CompileCommand=exclude,android.database.sqlite.SQLiteDatabase::*")
}
// 12-S7 (design 8-8): -Pfutacha.recordHistoryOnTable=true writes quality/compat-sql-log/history-on-table.tsv again
// (HistoryOnTableStatementPinTest); without it the test compares with the pin.
val recordHistoryOnTable = providers.gradleProperty("futacha.recordHistoryOnTable").orElse("false")
tasks.withType<Test>().matching { it.name == "testDebugUnitTest" }.configureEach {
    inputs.property("futacha.recordHistoryOnTable", recordHistoryOnTable)
    systemProperty("futacha.recordHistoryOnTable", recordHistoryOnTable.get())
}
// Phase 14 stage 1 (design 3-1): whole-screen pictures. -Pfutacha.screenshots=record writes the baselines
// (shared/src/test/screenshots), =verify compares with them and fails on a difference; without it the screenshot
// tests draw their screens and write nothing (a plain unit-test run, and CI on Linux where text is drawn differently).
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
// Phase 14 stage 1 (design 3-2): the records of fixed steps (shared/src/test/recompositions): recomposition counts, the
// requests and SQL of としあき(仮)'s steps, and the gestures. They do not depend on how text is drawn, so every check
// compares them. -Pfutacha.recompositions=record writes the records again.
// They run in their own task, each class in a fresh JVM, as they were recorded: in the full unit run the classes that ran
// before in the same JVM raised the counts (toshiaki's thread 482 -> 507, 2026-12-09), and the statement-log runs below
// do not take them (their SQL timing is not fixed, as the request record notes).
val recompositions = providers.gradleProperty("futacha.recompositions").orElse("verify")
val recordedStepsPattern = "com.valoser.futacha.shared.ui.recomposition.*"
// The tests the statement-log runs leave out (they are compared by their own files). Every unit run gets the list, so
// the log's naming check (CompatSqlLogForTest) runs in the everyday runs too and knows which stores need no name.
val outsideTheStatementLog = listOf(recordedStepsPattern, "com.valoser.futacha.shared.ui.screenshot.*")
tasks.withType<Test>().configureEach {
    systemProperty("futacha.compatSqlLogOutside", outsideTheStatementLog.joinToString(","))
}
tasks.withType<Test>().matching { it.name == "testDebugUnitTest" }.configureEach {
    filter { excludeTestsMatching(recordedStepsPattern) }
}
val recordedSteps = tasks.register<Test>("recordedSteps") {
    group = "verification"
    description = "The records of fixed steps (recompositions, requests and SQL, gestures), each class in a fresh JVM"
    val unit = tasks.named<Test>("testDebugUnitTest").get()
    testClassesDirs = unit.testClassesDirs
    classpath = unit.classpath
    systemProperties(unit.systemProperties)
    jvmArgs(unit.jvmArgs.orEmpty())
    jvmArgumentProviders.addAll(unit.jvmArgumentProviders)
    maxHeapSize = unit.maxHeapSize
    forkEvery = 1
    filter { includeTestsMatching(recordedStepsPattern) }
    inputs.property("futacha.recompositions", recompositions)
    // record-max keeps, for each step of the recomposition counts, the higher of the file and the run (the others verify):
    // the counts move with the order background results arrive in, so the record is the highest of a few runs.
    when (val mode = recompositions.get()) {
        "record", "record-max", "verify" -> systemProperty("futacha.recompositions", mode)
        else -> throw GradleException("futacha.recompositions is record, record-max or verify")
    }
    inputs.dir("src/test/recompositions").optional().withPathSensitivity(PathSensitivity.RELATIVE)
    if (recompositions.get() != "verify") outputs.upToDateWhen { false }
}
tasks.named("check") { dependsOn(recordedSteps) }
// The counts depend on the CPU being free: with every core busy, toshiaki's steps recomposed 10-40 % more in each of
// 5 runs (2026-12-10; loading arrives in more pieces). In a full check they run alone, after the heavy tasks.
recordedSteps.configure {
    mustRunAfter(
        "testDebugUnitTest", "compatSqlLogFramework", "compatSqlLogRoom", "lintAnalyzeDebug", "detekt",
        ":app-android:testDebugUnitTest", ":app-android:lintAnalyzeDebug", ":app-android:assembleDebug", ":app-android:detekt",
        ":app-wear:testDebugUnitTest", ":app-wear:lintAnalyzeDebug", ":app-wear:detekt", ":core-wearable:test"
    )
}
val kspAndroidTest = configurations.maybeCreate("kspAndroidTest")
val kspTest = configurations.maybeCreate("kspTest")
// 12-S0 (design 8-2): the unit tests declare their own small Room databases to check Room's behaviour.
dependencies { add("kspTest", libs.androidx.room.compiler) }
configurations.matching { it.name.startsWith("ksp") && it.name.endsWith("KotlinProcessorClasspath") }.configureEach {
    extendsFrom(
        when {
            name.contains("AndroidTest") -> kspAndroidTest
            name.contains("UnitTest") -> kspTest
            else -> configurations.getByName("ksp")
        }
    )
}
androidComponents {
    onVariants(selector().all()) { variant ->
        (listOf(variant) + variant.nestedComponents).forEach { component ->
            val taskName = "ksp${component.name.replaceFirstChar(Char::uppercase)}Kotlin"
            // Phase 14 11-B3: the static (hand-written) source folders. `all` also holds generated folders, KSP's own
            // among them, and with buildSrc gone from the build classpath kspXKotlin depended on itself through it
            // ("Circular dependency"). KSP generates from the written sources only.
            val roots = listOfNotNull(component.sources.java?.static, component.sources.kotlin?.static)
            tasks.withType<com.google.devtools.ksp.gradle.KspAATask>()
                .matching { it.name == taskName }
                .configureEach { roots.forEach { kspConfig.sourceRoots.from(it) } }
        }
    }
}

// 12-S1 (design part 2, 2-3): the statement log of the compatibility store's unit tests (CompatSqlLogForTest).
// compatSqlLogFramework runs the unit tests with every store made by androidCompatibilityStore() recording its CompatSql
// calls on today's helper (a); compatSqlLogRoom the same on Room (b). compatSqlLogCheck compares (b) with (a) line by
// line and both with the pinned (a) log, quality/compat-sql-log/a.tsv (each log's SHA-256 and length: the logs
// themselves are about 40 MB), and fails on any difference (build/compat-sql-log/diff.txt). compatSqlLogRecord pins a
// new (a) log after a deliberate change to the store's SQL.
val compatSqlLogDir = layout.buildDirectory.dir("compat-sql-log")
val compatSqlLogPinned = rootProject.layout.projectDirectory.file("quality/compat-sql-log/a.tsv")
// Logs whose statements depend on thread timing (concurrent writers, a collector racing a write): they must exist in
// both runs but are not compared line by line. One log name per line, a tab, the reason.
val compatSqlLogTiming = rootProject.layout.projectDirectory.file("quality/compat-sql-log/timing-dependent.tsv")
// 12-S4 (design part 2, 5-2): logs of tests that write or read the patrol results through the store. On Room the results
// are on watch_result once imported, and those statements run off the log (CompatWatchResultRows), so (b) is compared
// with (a) without its statements on compat_preference for a key `compat.watcher.result.<0..499>`; (a) is still
// pinned and (b) is not. One log name per line, a tab, the reason.
val compatSqlLogRoomMoved = rootProject.layout.projectDirectory.file("quality/compat-sql-log/room-moved.tsv")
listOf("compatSqlLogFramework" to "a", "compatSqlLogRoom" to "b").forEach { (taskName, mode) ->
    tasks.register<Test>(taskName) {
        group = "verification"
        description = "Unit tests with the compatibility store's statement log ($mode)"
        val unit = tasks.named<Test>("testDebugUnitTest").get()
        testClassesDirs = unit.testClassesDirs
        classpath = unit.classpath
        systemProperties(unit.systemProperties)
        jvmArgs(unit.jvmArgs.orEmpty())
        jvmArgumentProviders.addAll(unit.jvmArgumentProviders)
        maxHeapSize = unit.maxHeapSize
        val output = compatSqlLogDir.get().dir(mode).asFile
        // The step records and the whole-screen pictures are compared by their own files, not by a statement log.
        filter { outsideTheStatementLog.forEach(::excludeTestsMatching) }
        systemProperty("futacha.compatSqlLog", mode)
        systemProperty("futacha.compatSqlLogDir", output.absolutePath)
        outputs.dir(output)
        outputs.upToDateWhen { false }
        doFirst { output.deleteRecursively() }
    }
}
tasks.register("compatSqlLogCheck") {
    group = "verification"
    description = "The statement logs (a) and (b) equal each other and the pinned (a) log"
    dependsOn("compatSqlLogFramework", "compatSqlLogRoom")
    mustRunAfter("compatSqlLogRecord")
    val pinnedFile = compatSqlLogPinned.asFile
    val timingFile = compatSqlLogTiming.asFile
    val movedFile = compatSqlLogRoomMoved.asFile
    val logs = compatSqlLogDir.get().asFile
    doLast {
        val timing = timingFile.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.substringBefore('\t') }.toSet()
        val movedStatement = Regex("sql=compat_preference.*compat\\.watcher\\.result\\.([0-9]|[1-9][0-9]|[1-4][0-9][0-9])[),\\]]")
        val moved = movedFile.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.substringBefore('\t') }.toSet()
        fun all(dir: File) = dir.listFiles { file -> file.name.endsWith(".log") }.orEmpty().associateBy { it.name }
        fun files(dir: File) = all(dir).filterKeys { it !in timing }
        fun manifest(dir: File) = files(dir).toSortedMap().map { (name, file) ->
            val bytes = file.readBytes()
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            "$sha\t${bytes.count { it == '\n'.code.toByte() }}\t$name"
        }
        require(pinnedFile.isFile) { "No pinned log $pinnedFile: run compatSqlLogRecord" }
        val pinned = pinnedFile.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        val report = StringBuilder()
        var failed = false
        // (b) against (a), line by line: the comparison of design part 2, 2-3.
        listOf("a", "b").forEach { mode ->
            (timing - all(File(logs, mode)).keys).sorted().forEach { failed = true; report.append("($mode) no log for $it (timing-dependent)\n") }
        }
        report.append("${timing.size} timing-dependent logs not compared line by line ($timingFile)\n")
        val a = files(File(logs, "a"))
        val b = files(File(logs, "b"))
        (a.keys - b.keys).sorted().forEach { failed = true; report.append("(b) no log for $it\n") }
        (b.keys - a.keys).sorted().forEach { failed = true; report.append("(b) a log (a) does not have: $it\n") }
        (moved - a.keys).sorted().forEach { failed = true; report.append("(a) no log for $it (room-moved)\n") }
        report.append("${moved.size} logs compared without the statements on rows moved to their tables ($movedFile)\n")
        (a.keys intersect b.keys).sorted().forEach { name ->
            val expected = a.getValue(name).readLines().let { lines ->
                if (name in moved) lines.filterNot { movedStatement.containsMatchIn(it) } else lines
            }
            val actual = b.getValue(name).readLines()
            if (expected != actual) {
                failed = true
                val at = expected.indices.firstOrNull { it >= actual.size || expected[it] != actual[it] } ?: expected.size
                report.append("(b) $name differs at line ${at + 1} (${expected.size} in (a), ${actual.size} in (b))\n")
                report.append("  (a): ${expected.getOrNull(at)}\n  (b): ${actual.getOrNull(at)}\n")
            }
        }
        // Both against the pinned (a) manifest (SHA-256 and line count of each log).
        listOf("a", "b").forEach { mode ->
            val now = manifest(File(logs, mode)).let { lines -> if (mode == "a") lines else lines.filter { it.substringAfterLast('\t') !in moved } }
            val pinned = if (mode == "a") pinned else pinned.filter { it.substringAfterLast('\t') !in moved }
            (pinned - now.toSet()).forEach { failed = true; report.append("($mode) pinned, not seen now: $it\n") }
            (now - pinned.toSet()).forEach { failed = true; report.append("($mode) now, not pinned: $it\n") }
            report.append("($mode) ${now.size} logs, ${now.sumOf { it.split('\t')[1].toInt() }} statements\n")
        }
        File(logs, "diff.txt").writeText(report.toString())
        println(report)
        if (failed) throw GradleException("The statement logs differ: see ${File(logs, "diff.txt")}")
    }
}
tasks.register("compatSqlLogRecord") {
    group = "verification"
    description = "Pins the helper's statement log (a): quality/compat-sql-log/a.tsv"
    dependsOn("compatSqlLogFramework")
    val pinnedFile = compatSqlLogPinned.asFile
    val timingFile = compatSqlLogTiming.asFile
    val logs = compatSqlLogDir.get().dir("a").asFile
    doLast {
        val timing = timingFile.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.substringBefore('\t') }.toSet()
        val lines = logs.listFiles { file -> file.name.endsWith(".log") && file.name !in timing }.orEmpty().sortedBy { it.name }.map { file ->
            val bytes = file.readBytes()
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            "$sha\t${bytes.count { it == '\n'.code.toByte() }}\t${file.name}"
        }
        require(lines.isNotEmpty()) { "No (a) log in $logs" }
        pinnedFile.parentFile.mkdirs()
        pinnedFile.writeText(
            "# 12-S1 (design part 2, 2-3): the compatibility store's statement log (a), on today's helper, per store made by\n" +
                "# androidCompatibilityStore() in the unit tests (but those in timing-dependent.tsv). SHA-256, statements, log name.\n" +
                "# Written by" +
                " :shared:compatSqlLogRecord, checked by :shared:compatSqlLogCheck (normalization: CompatSqlLogForTest.kt).\n" +
                lines.joinToString("\n", postfix = "\n")
        )
    }
}
