package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.mutableStateOf
import com.valoser.futacha.shared.classic.ClassicBoardDefaultText
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.TabReplyCount
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.ui.LastingWork
import com.valoser.futacha.shared.util.JvmFileSystem
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.InvocationTargetException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A としあき(仮) thread that was fetched is shown whatever of it can be stored. Every write of the load fails in turn (a full
 * disk, a thread longer than the store takes): the new posts are on screen each time, and the message says "not stored",
 * never "could not be fetched".
 */
@RunWith(RobolectricTestRunner::class)
class ThreadShownWhenItCannotBeStoredTest {
    private val url = "https://may.2chan.net/b/res/100.htm"
    private val tab = ClassicTab(
        compatTabKey(url), url, url, compatBoardKey("https://may.2chan.net/b/"), "board", "100", "No.100",
        insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 2
    )

    private fun page(posts: Int) = ThreadPage("100", "board", null, null, (0 until posts).map {
        Post(id = "${100 + it}", order = it, author = "名無し", subject = "無念", timestamp = "26/12/22(火)10:00:0$it",
            messageHtml = "本文$it", imageUrl = "https://may.2chan.net/b/src/$it.jpg", thumbnailUrl = "https://may.2chan.net/b/thumb/${it}s.jpg")
    })

    private class Loaded(val writes: List<String>, val shown: List<String>, val error: String?)

    /** One load of three posts over two cached ones; the write number [failing] (from 0) fails, or none (-1). */
    private fun load(failing: Int): Loaded = runBlocking {
        val root = Files.createTempDirectory("thread-not-stored").toFile()
        try {
            val real = androidCompatibilityStore(JvmFileSystem(root))
            real.initialize()
            real.importModernBoards(listOf(BoardSummary("b", "board", "", "https://may.2chan.net/b/", "")))
            real.openTab(tab)
            val _ = real.saveThreadSnapshot(page(2).toCompatThreadSnapshot(tab.key, 10), TabReplyCount.Counted(1))
            val writes = mutableListOf<String>()
            val store = java.lang.reflect.Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, args ->
                val reads = method.name.startsWith("load") || method.name.startsWith("get") || method.name.startsWith("is")
                if (!reads) {
                    writes += method.name
                    check(writes.size - 1 != failing) { "database or disk is full" }
                }
                try {
                    method.invoke(real, *args.orEmpty())
                } catch (thrown: InvocationTargetException) {
                    throw thrown.targetException
                }
            } as ClassicStore
            val repository = object : BoardRepository by FakeBoardRepository() {
                override suspend fun getThreadByUrl(threadUrl: String) = page(3)
            }
            var defaults = ClassicBoardDefaultText()
            val opening = ToshiakiThreadOpeningState()
            val lastingScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
            loadToshiakiThreadLocked(
                manual = true, refreshOnActivation = true, bypassCache = true, archiveBaseUrl = null,
                // As the app's own lasting scope: work that fails there ends alone.
                lasting = LastingWork.onTheTestsScope(lastingScope), boardDefaultTextRef = StateRef({ defaults }, { defaults = it }),
                opening = opening, httpClient = null, latestOwnPostNos = mutableStateOf(emptySet()), loadMutex = Mutex(),
                onArchiveReportEnqueued = {}, preferences = emptyMap(),
                readAloud = ToshiakiReadAloudState(false, false, false), repository = repository, store = store, tab = tab,
                tabs = listOf(tab)
            )
            Loaded(writes, opening.snapshotState.value?.posts.orEmpty().map { it.postNo }, opening.errorState.value)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun everyWriteOfALoadFailsInTurnAndTheFetchedPostsAreShown() {
        val good = load(failing = -1)
        assertEquals(listOf("100", "101", "102"), good.shown)
        assertNull(good.error)
        for (needed in listOf("updateTabIfPresent", "upsertHistory", "saveThreadSnapshot")) assertTrue(needed in good.writes, "$needed was not tried: ${good.writes}")
        for (n in good.writes.indices) {
            val bad = load(failing = n)
            assertEquals(listOf("100", "101", "102"), bad.shown, "write $n (${good.writes[n]}) failed")
            // The note for the archive server is not the thread: its failure is only logged.
            if (good.writes[n] in setOf("updateTabIfPresent", "upsertHistory", "saveThreadSnapshot")) {
                assertEquals(TOSHIAKI_THREAD_NOT_STORED_MESSAGE, bad.error, "write $n (${good.writes[n]})")
            }
        }
    }
}
