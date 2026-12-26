package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.testing.letTimePass
import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.util.staged
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.repo.aimoge.AimogePendingExtras
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Audit PST-01: the 2nd and 3rd あいもげ pictures go only with the form that picked them, and only while it still shows
 * the first picture they were picked with. Before, one app-wide slot kept them until any later post on the board.
 */
@RunWith(RobolectricTestRunner::class)
class AimogeExtrasOwnerTest {
    @get:Rule val never = NeverCalled()

    @get:Rule val compose = createComposeRule()

    private val board = "https://nijiurachan.net/b/ai2/"
    private fun img(n: Int, name: String = "p$n.jpg") = ImageData(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), n.toByte()), name)

    private var thread by mutableStateOf<String?>("A")
    /** The form's attachment (SanitizedAttachment step 5); [shows] puts a picture there as the form's own copy. */
    private var attachment by mutableStateOf<SanitizedAttachment?>(null)
    private fun shows(image: ImageData?) = image?.let(SanitizedAttachment::forTest)
    private val asIs: suspend (ImageData) -> Result<SanitizedAttachment> = { Result.success(SanitizedAttachment.forTest(it)) }
    private var owner: Any? = null
    /** Where the form's pictures are kept on the disk; null: in memory only. */
    private var keeper by mutableStateOf<com.valoser.futacha.shared.repo.aimoge.AimogeKeptExtras?>(null)
    private val notices = mutableListOf<String>()

    @BeforeTest fun on() { com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = true }
    @AfterTest fun clean() { AimogePendingExtras.clearAll(); com.valoser.futacha.shared.repo.aimoge.AimogeKeptExtras.clearKeepers(); com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = false }

    /** A post form of [thread] on [board]; none while [thread] is null (the screen was left). */
    private fun showForm(matchContent: Boolean = false) {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val shown = thread
            if (shown != null) owner = rememberAimogeExtrasOwner(attachment, shown, board, matchContent = matchContent,
                kept = keeper?.let { AimogeExtrasKeptIn(it, "test:$shown", board) }) { notices += it }
        }}
        compose.waitForIdle()
    }

    /** The multiple pick of the form now on screen; [processed] stands for the form's own copy of its first picture. */
    private fun pick(vararg pictures: ImageData, processed: (ImageData) -> ImageData? = { it }) {
        compose.runOnIdle {
            runBlocking {
                applyCompatPickedPictures(
                    pictures.toList().staged(), attachment, attachmentAllowed = true, isAimoge = true, boardUrl = board,
                    setAttachment = { picked -> attachment = processed(picked)?.let { SanitizedAttachment.forTest(it, madeFrom = picked) }; true }, upload = { never("never") }, appendName = { never("never") },
                    owner = owner, prepareExtra = asIs, prepareUpload = asIs, isLatest = { true }
                )
            }
        }
        compose.waitForIdle()
    }

    private fun sendable() = compose.runOnIdle { AimogePendingExtras.forPost(board).map { it.fileName } }

    @Test
    fun threePickedInOneThreadAreNotSentWithASinglePictureInAnotherAfterBackingOut() {
        showForm()
        pick(img(1), img(2), img(3))
        assertEquals(listOf("p2.jpg", "p3.jpg"), sendable(), "they go with the first picture while the form shows it")
        thread = null
        attachment = null
        compose.waitForIdle()
        thread = "B"
        attachment = shows(img(9, "single.jpg"))
        compose.waitForIdle()
        assertTrue(sendable().isEmpty(), "the post in thread B carries only its own picture")
    }

    @Test
    fun removingTheFirstPictureForgetsTheRest() {
        showForm()
        pick(img(1), img(2), img(3))
        attachment = null
        compose.waitForIdle()
        assertTrue(sendable().isEmpty())
        attachment = shows(img(1))
        compose.waitForIdle()
        assertTrue(sendable().isEmpty(), "picking a picture again does not bring them back")
    }

    @Test
    fun aSinglePictureInPlaceOfTheFirstForgetsTheRest() {
        showForm()
        pick(img(1), img(2), img(3))
        attachment = shows(img(5, "other.png"))
        compose.waitForIdle()
        assertTrue(sendable().isEmpty())
    }

    @Test
    fun closingTheFormForgetsThem() {
        showForm()
        pick(img(1), img(2), img(3))
        thread = null
        compose.waitForIdle()
        assertTrue(sendable().isEmpty())
        assertTrue(AimogePendingExtras.of(board).isEmpty())
    }

    @Test
    fun movingTheFormToAnotherThreadForgetsThem() {
        showForm()
        pick(img(1), img(2), img(3))
        thread = "B"
        compose.waitForIdle()
        assertTrue(sendable().isEmpty())
    }

    @Test
    fun theFormsOwnCopyOfTheFirstKeepsThemAndAPickAddsToTheShownPicture() {
        showForm()
        pick(img(1), img(2), processed = { ImageData(byteArrayOf(1, 2), "p1.jpg") })
        assertEquals(listOf("p2.jpg"), sendable(), "a stripped or converted first picture still carries them")
        pick(img(3))
        assertEquals(listOf("p2.jpg", "p3.jpg"), sendable(), "a later pick adds to the picture on show")
    }

    @Test
    fun picturesWaitingForTheirFirstAreNotSentAndAnotherPictureDropsThem() {
        showForm()
        // The first picture is still being compressed (or asked about): the form shows nothing yet.
        pick(img(1), img(2), processed = { null })
        assertTrue(sendable().isEmpty(), "nothing goes until the form shows their first picture")
        attachment = shows(img(7, "different.jpg"))
        compose.waitForIdle()
        assertTrue(sendable().isEmpty())
        assertTrue(AimogePendingExtras.of(board).isEmpty())
    }

    // Final audit F-1: futacha closes its form when the post is sent, before the repository reads the pictures; the
    // form's end forgot them and the post went out with one picture. They are taken when the post is sent now.
    @Test
    fun thePicturesTakenWhenThePostIsSentGoEvenThoughTheFormClosesFirst() {
        showForm()
        pick(img(1), img(2), img(3))
        val capture = compose.runOnIdle { AimogePendingExtras.captureForPost(board, attachment) }
        thread = null // the reply dialog closes on the next frame
        compose.waitForIdle()
        assertTrue(sendable().isEmpty(), "a closed form's pictures go with no other post (PST-01)")
        val sent = runBlocking {
            com.valoser.futacha.shared.repo.aimoge.withAimogeExtras(capture) {
                kotlin.coroutines.coroutineContext[com.valoser.futacha.shared.repo.aimoge.AimogeExtraPictures]?.pictures?.map { it.fileName }
            }
        }
        assertEquals(listOf("p2.jpg", "p3.jpg"), sent)
    }

    // Final audit Z-1 (ふたったー風) and F-1 (futacha): a failed post closes the form and reopens it with its first
    // picture only; the 2nd and 3rd were forgotten and the retry went out with one picture.
    @Test
    fun theFormReopenedWithItsFirstPictureAfterAFailedPostTakesThemAgain() {
        showForm()
        pick(img(1), img(2), img(3))
        val first = attachment
        thread = null
        compose.waitForIdle()
        thread = "A"
        attachment = first
        compose.waitForIdle()
        assertEquals(listOf("p2.jpg", "p3.jpg"), sendable())
        assertEquals(2, AimogePendingExtras.of(board).size)
    }

    // Final audit Z-2 (としあき(仮)): leaving the post screen and coming back restores the first picture from the draft
    // (a new copy read from a file); the 2nd and 3rd were dropped silently.
    @Test
    fun thePostScreenOpenedAgainWithItsDraftsPictureTakesThemAgainButNotInAnotherThread() {
        showForm(matchContent = true)
        pick(img(1), img(2), img(3))
        thread = null
        attachment = null
        compose.waitForIdle()
        thread = "B"
        attachment = shows(img(1, "restored.jpg")) // the same bytes, in another thread's form
        compose.waitForIdle()
        assertTrue(sendable().isEmpty(), "another thread's form does not take them")
        attachment = null
        thread = "A"
        compose.waitForIdle()
        assertTrue(sendable().isEmpty(), "nothing goes while the draft is still being read")
        attachment = shows(img(1, "restored.jpg"))
        compose.waitForIdle()
        assertEquals(listOf("p2.jpg", "p3.jpg"), sendable())
    }

    @Test
    fun aParkedFormShowingAnotherPictureForgetsThem() {
        showForm()
        pick(img(1), img(2), img(3))
        thread = null
        compose.waitForIdle()
        thread = "A"
        attachment = shows(img(1)) // picked again: another object, not the picture the form showed
        compose.waitForIdle()
        assertTrue(sendable().isEmpty())
        assertTrue(AimogePendingExtras.captureForPost(board, attachment).let { runBlocking { AimogePendingExtras.picturesOf(it) } }.isEmpty())
    }

    // Final audit F-5: 送信 pressed while the 2nd and 3rd were still having their location removed posted one picture
    // and held the rest afterwards. The post waits for them now.
    @Test
    fun aPostSentWhileThePicturesAreStillPreparedWaitsForThem() {
        showForm()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val form = owner!!
        val picking = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            applyCompatPickedPictures(
                listOf(img(1), img(2), img(3)).staged(), null, attachmentAllowed = true, isAimoge = true, boardUrl = board,
                setAttachment = { attachment = shows(it); true }, upload = { never("never") }, appendName = { never("never") },
                owner = form, prepareExtra = { gate.await(); Result.success(SanitizedAttachment.forTest(it)) }, prepareUpload = asIs, isLatest = { true }
            )
        }
        compose.waitUntil(5_000) { attachment != null }
        compose.waitForIdle()
        val capture = AimogePendingExtras.captureForPost(board, attachment)
        val sent = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async {
            com.valoser.futacha.shared.repo.aimoge.withAimogeExtras(capture) {
                kotlin.coroutines.coroutineContext[com.valoser.futacha.shared.repo.aimoge.AimogeExtraPictures]?.pictures?.map { it.fileName }
            }
        }
        compose.letTimePass(200)
        assertTrue(!sent.isCompleted, "the post waits while they are prepared")
        gate.complete(Unit)
        assertEquals(listOf("p2.jpg", "p3.jpg"), runBlocking { kotlinx.coroutines.withTimeout(5_000) { sent.await() } })
        runBlocking { picking.join() }
    }

    // Gemini 12-07 r2 R2-H1: a reopened draft's first picture replaced by its copy without the place keeps the rest.
    @Test
    fun theRestStayWithTheFirstPicturesCopyWithoutItsPlace() {
        showForm()
        pick(img(1), img(2), img(3))
        val shownFirst = compose.runOnIdle { attachment!! }
        AimogePendingExtras.keepWithCopyOf(shownFirst)
        // The copy is made from the shown picture (the location strip records it, as every factory does).
        attachment = SanitizedAttachment.forTest(shownFirst.image.copy(bytes = byteArrayOf(7)), madeFrom = shownFirst.image)
        compose.waitForIdle()
        assertEquals(listOf("p2.jpg", "p3.jpg"), sendable())
    }

    // aimg 01a2a032: the app ended while a post with three pictures was being written, and only the first came back.
    @Test
    fun allThreePicturesComeBackAfterTheAppEnded() {
        val files = com.valoser.futacha.shared.util.FaultyFileSystem()
        keeper = com.valoser.futacha.shared.repo.aimoge.AimogeKeptExtras.ofANewProcess(files)
        showForm(matchContent = true)
        pick(img(1), img(2), img(3))
        waitForKept(files, count = 2)
        endTheProcess(files)
        attachment = shows(img(1)) // the draft's picture, read back from its file
        compose.waitUntil(5_000) { sendable() == listOf("p2.jpg", "p3.jpg") }
        assertEquals(listOf("2枚目からの画像も戻しました（合わせて3枚）"), compose.runOnIdle { notices.toList() })
        // Taken off now: nothing of them stays for the next start.
        attachment = null
        compose.waitForIdle()
        compose.waitUntil(5_000) { files.snapshot().keys.none { "aimoge_extras" in it } }
    }

    private fun waitForKept(files: com.valoser.futacha.shared.util.FaultyFileSystem, count: Int) = compose.waitUntil(5_000) {
        val kept = files.snapshot().filterKeys { "aimoge_extras" in it }
        kept.keys.count { "/p-" in it } == count && kept.entries.any { (path, bytes) ->
            path.endsWith("manifest.json") && "/p-" !in path && "p-" in bytes.toByteArray().decodeToString()
        }
    }

    /** What was in memory is gone; the files stay. The form opens again without its picture yet. */
    private fun endTheProcess(files: com.valoser.futacha.shared.util.FaultyFileSystem) {
        thread = null
        attachment = null
        compose.waitForIdle()
        AimogePendingExtras.clearAll()
        files.restart()
        keeper = com.valoser.futacha.shared.repo.aimoge.AimogeKeptExtras.ofANewProcess(files)
        thread = "A"
        compose.waitForIdle()
    }
}
