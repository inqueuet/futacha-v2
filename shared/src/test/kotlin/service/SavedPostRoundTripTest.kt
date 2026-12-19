package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.PostAttachment
import com.valoser.futacha.shared.model.QuoteReference
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Every field of a [Post] (and of each of its files) comes back from a save, but the ones rebuilt from the bodies. A
 * field [Post] gains fails [theFixtureSetsEveryField] until the fixture sets it, and then
 * [everyFieldComesBackFromASave] until the save keeps it (the poster's ID and the 削除 and 隔離 marks were dropped).
 */
class SavedPostRoundTripTest {
    private val rebuiltFromTheBodies = setOf("referencedCount", "quoteReferences", "quoteReferencesParsed")
    private val web = "https://may.2chan.net/b"
    private val full = Post(
        id = "7", order = 3, author = "なまえ", subject = "題", timestamp = "24/12/18(水)", posterId = "ID:abc",
        messageHtml = "本文", imageUrl = "$web/src/7.jpg", thumbnailUrl = "$web/thumb/7s.jpg", saidaneLabel = "そうだね×3",
        isDeleted = true, isIsolated = true, referencedCount = 2, quoteReferences = listOf(QuoteReference(">>1", listOf("1"))),
        mail = "sage", thumbnailWidth = 125, thumbnailHeight = 100, imageFileSizeBytes = 12_345, quoteReferencesParsed = true,
        attachments = listOf(
            PostAttachment("$web/src/7.jpg", "$web/thumb/7s.jpg", 640, 480, 125, 100, 12_345, "image/jpeg"),
            PostAttachment("$web/src/7b.mp4", "$web/thumb/7bs.jpg", 1280, 720, 250, 140, 99_999, "video/mp4")
        ),
        siteUuid = "u-7", displayNumber = 12
    )
    private val bare = Post(id = "7", author = null, subject = null, timestamp = "", messageHtml = "", imageUrl = null, thumbnailUrl = null)

    private fun fields(type: Class<*>) = type.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }.onEach { it.isAccessible = true }

    @Test
    fun theFixtureSetsEveryField() {
        for (f in fields(Post::class.java)) if (f.name != "id") assertNotEquals(f.get(bare), f.get(full), "set ${f.name} in the fixture")
        val bareFile = PostAttachment(url = "")
        for (f in fields(PostAttachment::class.java)) assertNotEquals(f.get(bareFile), f.get(full.attachments[1]), "set ${f.name} in the fixture")
    }

    @Test
    fun everyFieldComesBackFromASave() = runBlocking {
        val saved = buildThreadSaveSavedPost(full, resolveThreadSavePostMedia(full, emptyMap()), emptyMap())
        val metadata = SavedThreadMetadata("t", "b", "may/b", "$web/", "T", savedAt = 0L, expiresAtLabel = null,
            posts = listOf(saved), totalSize = 0L)
        val json = Json { ignoreUnknownKeys = true }
        val stored = json.decodeFromString<SavedThreadMetadata>(json.encodeToString(metadata))
        val back = stored.toThreadPage(InMemoryFileSystem(), baseDirectory = "manual").posts.single()
        for (f in fields(Post::class.java)) if (f.name !in rebuiltFromTheBodies) assertEquals(f.get(full), f.get(back), f.name)
    }
}
