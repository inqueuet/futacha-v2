package com.valoser.futacha.shared.ui

import java.io.File

/**
 * Phase 14 readability: long screen functions were split into files of the same package without changing what they
 * do. The source tests that read one screen file read all its pieces, joined, so each still checks the same code.
 * (The toshiaki app's pieces are listed in `ui/toshiaki/CompatAppSources`.)
 */
internal object ScreenSources {
    val FTUTTER_APP = listOf(
        "ui/ftutter/FtutterApp.kt",
        "ui/ftutter/FtutterAppActions.kt",
        "ui/ftutter/FtutterAppFrame.kt",
        "ui/ftutter/FtutterAppHosts.kt",
        "ui/ftutter/FtutterAppPanes.kt",
        "ui/ftutter/FtutterThreadHost.kt",
    )
    val FTUTTER_THREAD = listOf("ui/ftutter/FtutterThread.kt", "ui/ftutter/FtutterThreadParts.kt", "ui/ftutter/FtutterPostViews.kt")
    val FUTABER_APP = listOf(
        "ui/futaber/FutaberApp.kt",
        "ui/futaber/FutaberAppHosts.kt",
        "ui/futaber/FutaberAppLayout.kt",
        "ui/futaber/FutaberAppActions.kt",
    )
    val FUTABER_THREAD = listOf("ui/futaber/FutaberThread.kt", "ui/futaber/FutaberThreadParts.kt")
    val TOSHIAKI_SETTINGS = listOf(
        "ui/toshiaki/ToshiakiSettingsScreen.kt",
        "ui/toshiaki/ToshiakiSettingsScaffold.kt",
        "ui/toshiaki/ToshiakiSettingsDialogHosts.kt",
    )
    val TOSHIAKI_CATALOG = listOf(
        "ui/toshiaki/ToshiakiCatalogScreen.kt",
        "ui/toshiaki/ToshiakiCatalogEffects.kt",
        "ui/toshiaki/ToshiakiCatalogLoading.kt",
        "ui/toshiaki/ToshiakiCatalogScaffold.kt",
        "ui/toshiaki/ToshiakiCatalogDialogHosts.kt",
    )
    /** FutachaApp and the pieces split out of FutachaAppContent (mode roots, effects, dialogs). */
    val FUTACHA_APP = listOf(
        "ui/FutachaApp.kt", "ui/FutachaModeRoots.kt", "ui/FutachaAppEffects.kt", "ui/FutachaAppDialogs.kt",
    )
    val FUTACHA_THREAD = listOf("ui/board/thread/ThreadScreen.kt", "ui/board/thread/ThreadScreenEffects.kt")

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "shared/src").isDirectory }

    fun file(path: String): File = File(root, "shared/src/main/kotlin/$path")

    /** The text of every piece, in the order given. */
    fun text(files: List<String>): String = files.joinToString("\n") { file(it).readText() }
}
