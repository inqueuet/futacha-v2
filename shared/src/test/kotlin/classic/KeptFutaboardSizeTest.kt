package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.service.toThreadPage
import com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtThreadHtml
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** 15.5 kept the original's size of a ふたボード picture as its thumbnail's: every way a kept thread is read puts it right. */
class KeptFutaboardSizeTest {
    private val board = "https://board.futakuro.com/may/"
    private val futaba = "https://may.2chan.net/b/"

    @Test fun aKeptCopyIsPutRightAndFutabasIsNotTouched() {
        fun kept(base: String, width: Int?, height: Int?) = normalizeCompatPostMedia(ClassicPostSnapshot(
            position = 0, postNo = "1", timestamp = "", messageHtml = "本文", imageUrl = "${base}src/1.png", thumbnailUrl = "${base}thumb/1s.jpg",
            thumbnailWidth = width, thumbnailHeight = height
        )).let { it.thumbnailWidth to it.thumbnailHeight }
        assertEquals(250 to 250, kept(board, 1254, 1254))
        assertEquals(250 to 141, kept(board, 1920, 1080))
        assertEquals(250 to 188, kept(board, 250, 188))
        assertEquals(null to null, kept(board, null, null))
        assertEquals(1254 to 1254, kept(futaba, 1254, 1254))
    }

    @Test fun aSavedThreadIsPutRight() {
        fun saved(base: String) = SavedThreadMetadata(
            threadId = "1", boardId = "b", boardName = "b", boardUrl = base, title = "t", savedAt = 1, expiresAtLabel = null,
            posts = listOf(SavedPost(
                id = "1", order = 0, author = null, subject = null, timestamp = "", messageHtml = "本文", originalImageUrl = "${base}src/1.png", localImagePath = null,
                originalVideoUrl = null, localVideoPath = null, originalThumbnailUrl = "${base}thumb/1s.jpg", localThumbnailPath = null, thumbnailWidth = 1920, thumbnailHeight = 1080
            )), totalSize = 0
        )
        fun size(base: String) = runBlocking { saved(base).toThreadPage(InMemoryFileSystem()) }.posts.single().let { it.thumbnailWidth to it.thumbnailHeight }
        assertEquals(250 to 141, size(board))
        assertEquals(1920 to 1080, size(futaba))
    }

    @Test fun anMhtWrittenBeforeIsPutRight() {
        fun size(base: String) = FutaberMhtThreadHtml.parse(FutaberMhtThreadHtml.build("題", "${base}res/1.htm", "板", listOf(Post(
            id = "1", order = 0, author = null, subject = null, timestamp = "", messageHtml = "本文",
            imageUrl = "${base}src/1.png", thumbnailUrl = "${base}thumb/1s.jpg", thumbnailWidth = 1920, thumbnailHeight = 1080
        )))).single().let { it.thumbnailWidth to it.thumbnailHeight }
        assertEquals(250 to 141, size(board))
        assertEquals(1920 to 1080, size(futaba))
    }
}
