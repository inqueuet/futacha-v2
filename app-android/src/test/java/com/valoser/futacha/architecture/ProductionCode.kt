package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration

/**
 * The production code every structural test reads unless it says why not (ScanScopeArchitectureTest): every module with
 * production sources. Five tests read only `:shared` and `:app-android`, so the watch, the wearable core and the AI
 * runtime were never checked by them. The app's `debug` and `benchmarkRelease` code is read too: it is installed on
 * phones (the debug build, the benchmark build), so a log, an unbounded read or an outside intent there is one on a
 * device. Every other folder with code is listed with its reason in SourceSetScopeArchitectureTest.
 */
object ProductionCode {
    /** The modules with production sources (`:feature_ai` has none; `:baselineprofile` is a test of the app on a device). */
    val modules = listOf("shared", "app-android", "app-wear", "core-wearable", "ai-ort")

    /** Source sets read besides every module's `main`, as module to source set. */
    val otherSourceSets = listOf("app-android" to "debug", "app-android" to "benchmarkRelease")

    val files: List<KoFileDeclaration> by lazy {
        modules.flatMap { Konsist.scopeFromProduction(moduleName = it, sourceSetName = "main").files } +
            otherSourceSets.flatMap { (module, set) -> Konsist.scopeFromProduction(moduleName = module, sourceSetName = set).files }
    }
}

/**
 * What [of] finds in the code of each file name. Files of one name (13 pairs, as the phone's and the watch's
 * `ThreadScreen.kt`) are read as one text: a map made file by file held only the last of them, and a rule read the
 * watch's screen where it named the phone's.
 */
fun <T> List<KoFileDeclaration>.byName(of: (String) -> T): Map<String, T> =
    groupBy { it.nameWithExtension }.mapValues { (_, same) -> of(same.joinToString("\n") { it.text }) }

/** The counts of files, by name, those of one name added up. */
fun List<Pair<String, Int>>.sumByName(): Map<String, Int> = groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
