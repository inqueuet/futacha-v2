package com.valoser.futacha.shared.ui.aimoge

import com.valoser.futacha.shared.repo.aimoge.AimogeBoardInfo
import com.valoser.futacha.shared.ui.board.mix.mixBoardsToAsk
import com.valoser.futacha.shared.ui.board.mix.mixConfirmName
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A board whose rating `/boards` cannot give is asked about, never added as all ages. */
class AimogeBoardRatingTest {
    private val url = "https://nijiurachan.net/b/ai2/"
    private fun info(r18: Boolean, at: String = url) = AimogeBoardInfo("ai2", "AI", at, r18 = r18)

    @Test fun theRatingIsTheListsAndUnconfirmedWhenItCannotSay() = runBlocking {
        assertEquals(AimogeAgeRating.R18, lookupAimogeBoard(url, { listOf(info(true)) }).rating)
        assertEquals(AimogeAgeRating.AllAges, lookupAimogeBoard(url, { listOf(info(false)) }).rating)
        assertEquals(AimogeAgeRating.AllAges, lookupAimogeBoard(url, { listOf(info(false, url.removeSuffix("/"))) }).rating,
            "a slash more or less is the same board")
        for (load in listOf<suspend () -> List<AimogeBoardInfo>>(
            { error("offline") },
            { throw java.net.SocketTimeoutException("timeout") },
            { emptyList() },
            { listOf(info(false, "https://nijiurachan.net/b/other/")) },
        )) {
            assertEquals(AimogeAgeRating.Unconfirmed, lookupAimogeBoard(url, load).rating)
        }
    }

    @Test fun anUnconfirmedBoardIsAskedAboutInItsOwnWords() {
        val unconfirmed = AimogeBoardLookup(url, "AI", AimogeAgeRating.Unconfirmed)
        assertTrue(aimogeAddConfirmText(unconfirmed).startsWith(AIMOGE_UNCONFIRMED_RATING_TEXT))
        assertTrue("確認できませんでした" in mixConfirmName(unconfirmed))
        assertEquals("AI", mixConfirmName(unconfirmed.copy(rating = AimogeAgeRating.R18)))
    }

    @Test fun aMixAsksAboutR18AndUnconfirmedBoardsOnly() {
        val general = info(false, "https://nijiurachan.net/b/general/")
        val adult = info(true, "https://nijiurachan.net/b/adult/")
        val missing = "https://nijiurachan.net/b/missing/"
        val asked = mixBoardsToAsk(listOf(general, adult), listOf(general.url, adult.url, missing))
        assertEquals(listOf(adult.url, missing), asked.map { it.url })
        assertEquals(listOf(AimogeAgeRating.R18, AimogeAgeRating.Unconfirmed), asked.map { it.rating })
        assertTrue(asked.all { it.asksFirst })
        assertEquals(false, AimogeBoardLookup(url, "AI", AimogeAgeRating.AllAges).asksFirst)
    }
}
