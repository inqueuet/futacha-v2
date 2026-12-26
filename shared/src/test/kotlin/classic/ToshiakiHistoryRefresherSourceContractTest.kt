package compat

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** B8: ふたちゃ's history refresher reaches としあき(仮)'s history tools (the host passes it; the app hands it on). */
class ToshiakiHistoryRefresherSourceContractTest {
    @Test
    fun theHostPassesTheSharedRefresherAndTheAppHandsItToTheTools() {
        val host = com.valoser.futacha.shared.ui.ScreenSources.text(com.valoser.futacha.shared.ui.ScreenSources.FUTACHA_APP)
        val compatCall = host.substring(host.indexOf("ToshiakiApp("))
        assertTrue(compatCall.substring(0, compatCall.indexOf("onExitApplication")).contains("historyRefresher = sharedHistoryRefresher"))

        val app = File("src/main/kotlin/ui/toshiaki/ToshiakiApp.kt").readText()
        assertTrue(app.contains("historyRefresher: com.valoser.futacha.shared.service.HistoryRefresher? = null"))
        assertTrue(Regex("""ToshiakiAppContent\([\s\S]*?historyRefresher = historyRefresher""").containsMatchIn(app))
        assertTrue(Regex("""rememberCompatHistoryTools\([\s\S]*?historyRefresher = historyRefresher""").containsMatchIn(app))

        val tools = File("src/main/kotlin/ui/toshiaki/ToshiakiHistoryTools.kt").readText()
        // Same bounds as ふたちゃ's drawer refresh: no auto-saved copies, a few threads, a timeout.
        assertTrue(tools.contains("autoSaveBudgetMillis = 0L"))
        assertTrue(tools.contains("maxAutoSavesPerRun = 0"))
        assertTrue(tools.contains("withSilenceLimitOrNull(TOSHIAKI_HISTORY_REFRESH_TIMEOUT_MILLIS)"))
        assertTrue(tools.contains("HistoryRefresher.RefreshAlreadyRunningException"))
    }
}
