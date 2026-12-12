package com.valoser.futacha.shared.ui.toshiaki

import java.io.File

/**
 * Phase 14 stage 5 (7-1): `ToshiakiApp.kt` was split into files of the same package without changing a function
 * body. The source tests that read it read all its pieces, joined, so each still checks the same code as before.
 */
internal object CompatAppSources {
    val files = listOf(
        "ToshiakiApp.kt",
        "ToshiakiThreadDialogs.kt",
        "ToshiakiCatalogChrome.kt",
        "ToshiakiExtraction.kt",
        "ToshiakiNavigationDrawer.kt",
        "ToshiakiCatalogScreen.kt",
        "ToshiakiThreadScreen.kt",
        // pieces split out of ToshiakiApp / ToshiakiThreadScreen (Phase 14 readability)
        "ToshiakiAppActions.kt",
        "ToshiakiAppAiCommands.kt",
        "ToshiakiAppDrawer.kt",
        "ToshiakiThreadActions.kt",
        "ToshiakiAppFrame.kt",
        "ToshiakiThreadLoading.kt",
        "ToshiakiThreadScaffold.kt",
        "ToshiakiThreadDialogHosts.kt",
        "ToshiakiAppHosts.kt",
        "ToshiakiCatalogEffects.kt",
        "ToshiakiCatalogLoading.kt",
        "ToshiakiCatalogScaffold.kt",
        "ToshiakiCatalogDialogHosts.kt",
        "ToshiakiThreadEffects.kt",
    )

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "shared/src").isDirectory }

    /** The text of every piece, in the order above. */
    fun text(): String = files.joinToString("\n") { File(root, "shared/src/main/kotlin/ui/toshiaki/$it").readText() }
}
