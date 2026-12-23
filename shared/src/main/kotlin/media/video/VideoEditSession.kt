@file:MustUseReturnValues

package com.valoser.futacha.shared.media.video

import com.valoser.futacha.shared.util.AbandonedSessions
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.listFilesOrNothing
import com.valoser.futacha.shared.util.readStringWithin
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A video edit kept across the process ending, in the edit's own work folder (the imported copy and what an export
 * made are there already): the document and the export result, written when the app goes to the background (the folder
 * picker, a call), since a document can be tens of MB. The mark ([AbandonedSessions.KEPT_SESSION_MARK]) is written last
 * and makes the folder a kept session: the sweep of earlier processes' folders leaves it, and [read] reads only a whole
 * one. Each file is written whole or not at all (the app's own replacing write), so a process that ends while writing
 * leaves the previous copy. Closing the edit removes the folder as before; one no screen names again goes after its days
 * ([removeKeptOlderThan]).
 */
internal object VideoEditSession {
    private const val META = "session.json"
    private const val DOCUMENT = "document.json"
    private const val MAX_META_BYTES = 16L * 1024
    private const val MAX_DOCUMENT_BYTES = 64L * 1024 * 1024
    private val FOLDER = Regex("""device-video-([0-9]+)-[0-9a-z]+""")
    private val COPY = Regex("""input\.(mp4|webm)""")

    class Kept(val fileName: String, val displayName: String, val document: String?, val output: EditedVideo?)

    /** Keeps the edit of the copy [copyName] in [folder] (a source's work folder). */
    suspend fun keep(
        fileSystem: FileSystem,
        folder: String,
        copyName: String,
        displayName: String,
        documentText: String,
        output: EditedVideo?,
    ): Result<Unit> =
        runSuspendCatchingPreservingCancellation {
            require(COPY.matches(copyName)) { "Not an imported copy" }
            val folderPath = fileSystem.resolveAbsolutePath(folder).trimEnd('/')
            fileSystem.writeString("$folder/$DOCUMENT", documentText).getOrThrow()
            val meta = buildJsonObject {
                put("file", copyName)
                put("name", displayName)
                // Only an export result in this folder is kept (it goes with the folder).
                put("output", output?.takeIf { it.folder == folderPath }?.name?.let(::JsonPrimitive) ?: JsonNull)
            }
            fileSystem.writeString("$folder/$META", meta.toString()).getOrThrow()
            fileSystem.writeBytes("$folder/${AbandonedSessions.KEPT_SESSION_MARK}", ByteArray(0)).getOrThrow()
        }

    /** The edit kept in [folder]; null when there is none (never kept, cut short, or the folder is no edit's). */
    suspend fun read(fileSystem: FileSystem, folder: String): Result<Kept?> = runSuspendCatchingPreservingCancellation {
        if (!FOLDER.matches(folder.trimEnd('/').substringAfterLast('/'))) return@runSuspendCatchingPreservingCancellation null
        if (!fileSystem.exists("$folder/${AbandonedSessions.KEPT_SESSION_MARK}")) return@runSuspendCatchingPreservingCancellation null
        val meta = Json.parseToJsonElement(fileSystem.readStringWithin("$folder/$META", MAX_META_BYTES).getOrThrow()).jsonObject
        val file = meta.getValue("file").jsonPrimitive.content
        require(COPY.matches(file)) { "Not an imported copy" }
        val output = (meta["output"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
            ?.let { name -> EditedVideo.keptIn(fileSystem.resolveAbsolutePath(folder), name) }
            ?.takeIf { fileSystem.exists("$folder/${it.name}") }
        val document = if (fileSystem.exists("$folder/$DOCUMENT")) fileSystem.readStringWithin("$folder/$DOCUMENT", MAX_DOCUMENT_BYTES).getOrThrow() else null
        Kept(file, meta.getValue("name").jsonPrimitive.content, document, output)
    }

    /** Removes the kept edit in [folder] (the person gave it up); a folder that is no edit's is left alone. */
    suspend fun discard(fileSystem: FileSystem, folder: String): Result<Unit> =
        if (FOLDER.matches(folder.trimEnd('/').substringAfterLast('/'))) fileSystem.deleteRecursively(folder)
        else Result.failure(IllegalArgumentException("Not an edit's folder"))

    /** The edit in [folder] was opened again: its days start over ([removeKeptOlderThan]). */
    suspend fun openedAgain(fileSystem: FileSystem, folder: String): Result<Unit> = runSuspendCatchingPreservingCancellation {
        fileSystem.writeBytes("$folder/${AbandonedSessions.KEPT_SESSION_MARK}", ByteArray(0)).getOrThrow()
    }

    /** Whether [folder] holds a kept edit ([keep] ended at least once). */
    suspend fun isKept(fileSystem: FileSystem, folder: String): Boolean =
        fileSystem.exists("$folder/${AbandonedSessions.KEPT_SESSION_MARK}")

    /**
     * Removes the kept edits under [root] last kept or opened before [cutoffMillis] (no screen names them again); answers
     * how many. [named] is the edit this screen still names, which it may not have been able to open: it stays. When it was made does not decide: the open edit of a video picked last week was removed under the editor.
     */
    suspend fun removeKeptOlderThan(fileSystem: FileSystem, root: String, cutoffMillis: Long, named: String?): Result<Int> =
        runSuspendCatchingPreservingCancellation {
            var removed = 0
            for (name in fileSystem.listFilesOrNothing(root).map { it.substringAfterLast('/') }) {
                val made = FOLDER.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull() ?: continue
                val folder = "${root.trimEnd('/')}/$name"
                val mark = "$folder/${AbandonedSessions.KEPT_SESSION_MARK}"
                val used = maxOf(made, fileSystem.lastModifiedMillis(mark) ?: made)
                if (used < cutoffMillis && folder != named?.trimEnd('/') && fileSystem.exists(mark) &&
                    fileSystem.deleteRecursively(folder).isSuccess
                ) removed++
            }
            removed
        }
}
