@file:MustUseReturnValues

package com.valoser.futacha.shared.repo.aimoge

import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.SanitizedAttachment
import com.valoser.futacha.shared.util.WorkQueue
import com.valoser.futacha.shared.util.attachmentFromKeptFile
import com.valoser.futacha.shared.util.fnv1a64OfUtf16Units
import com.valoser.futacha.shared.util.hex16
import com.valoser.futacha.shared.util.listFilesOrNothing
import com.valoser.futacha.shared.util.markOfPicture
import com.valoser.futacha.shared.util.originOfPicture
import com.valoser.futacha.shared.util.presence
import com.valoser.futacha.shared.util.readBytesWithin
import com.valoser.futacha.shared.util.readStringWithin
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

internal const val AIMOGE_KEPT_EXTRAS_DIRECTORY = "private/aimoge_extras"
private const val MANIFEST = "manifest.json"
private const val MANIFEST_VERSION = 1
private const val MAX_MANIFEST_BYTES = 64L * 1024

/** What there is to tell the form after [AimogeKeptExtras.settle]. */
internal sealed interface KeptExtrasAnswer {
    data object NothingToTell : KeptExtrasAnswer

    /** The pictures kept before the app ended go with the post again. */
    data class BroughtBack(val count: Int) : KeptExtrasAnswer

    /** There were pictures kept with this first one, and they are gone (aged out, damaged). */
    data object Lost : KeptExtrasAnswer

    /** They could not be read this time; they stay kept, and the form opened again looks once more. */
    data object NotRead : KeptExtrasAnswer

    /** The form's pictures could not be kept: they would be lost with the process. */
    data object NotKept : KeptExtrasAnswer
}

/**
 * Keeps the 2nd and 3rd pictures of each あいもげ form ([AimogePendingExtras]) on the disk, so they come back with the
 * form's first picture after the app ended. They were held in memory only: the first came back with its draft, the others
 * were gone without a word, and the post went out with one picture (aimg 01a2a032).
 *
 * - One folder for each form, named by the draft the form is on. [settle] makes the folder say what the form holds now;
 *   it is called whenever that or the form's attachment changes, and reads what the form holds when its turn comes, so
 *   the folder ends as the newest state whatever order the calls end in.
 * - The one commit point is the manifest (written whole or not at all). It names the first picture the others go with, by
 *   that picture's bytes ([markOfPicture]), and the picture files. A keep writes it first with no files named, so a keep
 *   the app's end cut short says that there were pictures and that they are gone; from its first write on, those of an
 *   earlier choice never come back. A keep that fails is told at once and leaves nothing.
 * - They come back only to a form of the same name that shows the very picture they were picked with (or its copy made of
 *   the bytes the draft kept); a form showing another one forgets them, as [AimogePendingExtras.follow] does.
 * - What is brought back goes through the location check again: the type's promise holds for it too.
 * - Every operation runs on one queue for each file system, one at a time and holding no lock.
 * - [sweep]: pictures no form came back for go after [AIMOGE_KEPT_EXTRAS_DAYS]; their manifest stays longer, so the form
 *   that does come back is told that they are gone.
 */
internal class AimogeKeptExtras private constructor(private val files: FileSystem) {
    private val queue = WorkQueue("aimoge-extras", maxRequests = 64)

    /** What a form's folder holds, as this process knows it: the held list itself, or nothing (null). */
    private class Known(pictures: List<SanitizedAttachment>?, val formOf: Any?) {
        // Weak: what is held in memory stays bounded by AimogePendingExtras, not by this.
        private val list = pictures?.let { java.lang.ref.WeakReference(it) }
        val nothing: Boolean = pictures == null
        fun isOf(other: List<SanitizedAttachment>): Boolean = list?.get() === other
    }

    /** No entry: not looked at in this process. */
    private val folders = HashMap<String, Known>()

    private suspend fun <T> inTurn(work: suspend WorkQueue.Step.() -> T): Result<T> =
        queue.run(WorkQueue.CallerCancel.WaitsForItsWork, work)

    /**
     * Makes the folder of [form] say what [owner]'s form holds now. When it holds nothing: what it held before is
     * forgotten, and what another opening of the form kept (before the app ended, or let go of in memory for room) comes
     * back if the form shows its first picture ([attachment]). [stillShown]: whether the form is on screen with it still.
     */
    suspend fun settle(form: String, boardUrl: String, owner: Any, attachment: SanitizedAttachment?, stillShown: () -> Boolean): KeptExtrasAnswer =
        inTurn {
            val held = AimogePendingExtras.heldWithItsFirst(owner)
            val known = folders[form]
            when {
                held != null -> when {
                    // Picked, and the form does not show their first picture yet (compressing it, asking about it).
                    held.first == null -> KeptExtrasAnswer.NothingToTell
                    known?.isOf(held.pictures) == true -> {
                        folders[form] = Known(held.pictures, owner)
                        KeptExtrasAnswer.NothingToTell
                    }
                    else -> if (keep(form, owner, held.first, held.pictures)) KeptExtrasAnswer.NothingToTell else KeptExtrasAnswer.NotKept
                }
                // This very form held them and does not any more: taken off, another picture chosen, or sent.
                known?.formOf === owner -> { val _ = forget(form); KeptExtrasAnswer.NothingToTell }
                // No picture yet: the draft's may still be on its way back.
                attachment == null || known?.nothing == true || !stillShown() -> KeptExtrasAnswer.NothingToTell
                else -> bringBack(form, boardUrl, owner, attachment, stillShown)
            }
        }.getOrElse { failure ->
            Logger.e(TAG, "The pictures beside a post were not looked after this time", failure)
            if (AimogePendingExtras.heldWithItsFirst(owner) != null) KeptExtrasAnswer.NotKept else KeptExtrasAnswer.NothingToTell
        }

    private suspend fun WorkQueue.Step.keep(form: String, owner: Any, first: ImageData, pictures: List<SanitizedAttachment>): Boolean {
        val folder = folderOf(form)
        val mark = markOf(first)
        var whole = false
        folders.remove(form)
        try {
            files.writeString("$folder/$MANIFEST", manifestOf(mark, emptyList(), emptyList())).getOrThrow()
            val made = pictures.map { "p-${java.util.UUID.randomUUID()}" }
            pictures.forEachIndexed { index, picture -> files.writeBytes("$folder/${made[index]}", picture.bytes).getOrThrow() }
            commit {
                files.writeString("$folder/$MANIFEST", manifestOf(mark, made, pictures)).getOrThrow()
                whole = true
                folders[form] = Known(pictures, owner)
                // The pictures of the manifest before this one. What stays goes with the folder.
                files.listFilesOrNothing(folder).map { it.substringAfterLast('/') }.filter { it != MANIFEST && it !in made }
                    .forEach { old -> files.delete("$folder/$old").onFailure { Logger.w(TAG, "An older kept picture stays: ${it.message}") } }
            }
            return true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // whatever failed: told as not kept
            Logger.e(TAG, "The pictures beside a post could not be kept", failure)
            return false
        } finally {
            // Its own failure is told and does not take the place of what brought the code here.
            if (!whole) withContext(NonCancellable) {
                runSuspendCatchingPreservingCancellation { val _ = remove(folder) }
                    .onFailure { Logger.w(TAG, "What a keep cut short left was not removed: ${it.message}") }
            }
        }
    }

    /** False (and looked at again later) when something of it stays. */
    private suspend fun forget(form: String): Boolean {
        if (folders[form]?.nothing == true) return true
        val gone = remove(folderOf(form))
        if (gone) folders[form] = Known(null, formOf = null) else folders.remove(form)
        return gone
    }

    /** The manifest goes first: a removal cut short leaves nothing that reads as kept pictures. */
    private suspend fun remove(folder: String): Boolean {
        val presence = files.presence("$folder/$MANIFEST")
        val named = if (presence == FilePresence.Missing) Result.success(Unit) else files.delete("$folder/$MANIFEST")
        val rest = files.deleteRecursively(folder)
        (named.exceptionOrNull() ?: rest.exceptionOrNull())?.let { Logger.w(TAG, "Kept pictures were not removed: ${it.message}") }
        return rest.isSuccess
    }

    private suspend fun bringBack(form: String, boardUrl: String, owner: Any, shown: SanitizedAttachment, stillShown: () -> Boolean): KeptExtrasAnswer {
        val folder = folderOf(form)
        val text = when (val presence = files.presence("$folder/$MANIFEST")) {
            FilePresence.Missing -> { folders[form] = Known(null, formOf = null); return KeptExtrasAnswer.NothingToTell }
            is FilePresence.Unknown -> return notRead(presence.cause)
            FilePresence.Exists -> files.readStringWithin("$folder/$MANIFEST", MAX_MANIFEST_BYTES).getOrElse { return notRead(it) }
        }
        val manifest = parseManifest(text) ?: run { val _ = forget(form); return KeptExtrasAnswer.Lost }
        if (manifest.first != markOf(shown.image) && manifest.first != originOfPicture(shown.image).readBackAs) {
            if (stillShown()) { val _ = forget(form) } // another picture took their first one's place
            return KeptExtrasAnswer.NothingToTell
        }
        // A keep the app's end cut short.
        if (manifest.pictures.isEmpty()) { val _ = forget(form); return KeptExtrasAnswer.Lost }
        val pictures = manifest.pictures.map { kept ->
            val path = "$folder/${kept.file}"
            when (val presence = files.presence(path)) {
                FilePresence.Missing -> { val _ = forget(form); return KeptExtrasAnswer.Lost }
                is FilePresence.Unknown -> return notRead(presence.cause)
                FilePresence.Exists -> Unit
            }
            val bytes = files.readBytesWithin(path, com.valoser.futacha.shared.util.POST_ATTACHMENT_MAX_BYTES).getOrElse { return notRead(it) }
            if (bytes.size != kept.size) { val _ = forget(form); return KeptExtrasAnswer.Lost }
            attachmentFromKeptFile(ImageData(bytes, kept.name, isHandwriting = kept.drawn)).getOrElse { return notRead(it) }
        }
        if (!stillShown() || !AimogePendingExtras.bringBack(boardUrl, owner, pictures, shown)) return KeptExtrasAnswer.NothingToTell
        if (!stillShown()) {
            // The form left or changed its picture as they came: they stay kept, for its next opening.
            AimogePendingExtras.clearFor(owner)
            return KeptExtrasAnswer.NothingToTell
        }
        folders[form] = Known(pictures, owner)
        // Used today: its days start over. A failure changes nothing.
        files.writeString("$folder/$MANIFEST", text).onFailure { Logger.w(TAG, "Kept pictures keep their older time: ${it.message}") }
        return KeptExtrasAnswer.BroughtBack(pictures.size)
    }

    /** Reads every byte of the picture: on a background thread whatever thread asks. */
    private suspend fun markOf(image: ImageData): String = withContext(Dispatchers.Default) { markOfPicture(image) }

    private fun notRead(cause: Throwable): KeptExtrasAnswer {
        Logger.e(TAG, "Kept pictures could not be read; they stay kept", cause)
        return KeptExtrasAnswer.NotRead
    }

    /** A post took [pictures] and went out: their folder goes, also when no form is on screen to notice. */
    suspend fun sent(pictures: List<SanitizedAttachment>) {
        inTurn { folders.filterValues { it.isOf(pictures) }.keys.toList().forEach { val _ = forget(it) } }
            .onFailure { Logger.e(TAG, "Sent pictures stay kept until their days end", it) }
    }

    /** The person's clear of the kept attachments: every folder goes. A form on screen goes on with what it holds. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearAll(): Result<Unit> = inTurn {
        files.deleteRecursively(AIMOGE_KEPT_EXTRAS_DIRECTORY).getOrThrow()
        folders.keys.toList().forEach { folders[it] = Known(null, formOf = null) }
    }

    /** What no form came back for: a keep cut short goes now, pictures after their days, the manifest that tells of them later. */
    suspend fun sweep(nowMillis: Long): Result<Unit> = inTurn {
        val live = folders.filterValues { !it.nothing }.keys.map(::folderOf).toSet()
        files.listFilesOrNothing(AIMOGE_KEPT_EXTRAS_DIRECTORY).map { "$AIMOGE_KEPT_EXTRAS_DIRECTORY/${it.substringAfterLast('/')}" }
            .filter { it !in live }
            .forEach { folder ->
                when (files.presence("$folder/$MANIFEST")) {
                    FilePresence.Missing -> { val _ = remove(folder) } // every keep runs on this queue: none is under way
                    is FilePresence.Unknown -> Unit
                    FilePresence.Exists -> {
                        val age = files.lastModifiedMillis("$folder/$MANIFEST")?.let { nowMillis - it } ?: return@forEach
                        if (age > MANIFEST_DAYS * DAY_MILLIS) { val _ = remove(folder) }
                        else if (age > AIMOGE_KEPT_EXTRAS_DAYS * DAY_MILLIS) {
                            files.listFilesOrNothing(folder).map { it.substringAfterLast('/') }.filter { it != MANIFEST }
                                .forEach { old -> files.delete("$folder/$old").onFailure { Logger.w(TAG, "An aged picture stays: ${it.message}") } }
                        }
                    }
                }
            }
    }

    private class KeptPicture(val file: String, val name: String, val drawn: Boolean, val size: Int)
    private class Manifest(val first: String, val pictures: List<KeptPicture>)

    companion object {
        private const val TAG = "AimogeKeptExtras"
        private const val DAY_MILLIS = 86_400_000L
        private const val MANIFEST_DAYS = 180L
        private val FILE_NAME = Regex("""p-[0-9a-f-]{1,64}""")

        /**
         * One keeper (its queue, what it knows) for each file system, for the process's life (the app has one file
         * system): a post that goes out after its form closed still finds the folder to remove. The lock guards only the map.
         */
        private val keepers = java.util.IdentityHashMap<FileSystem, AimogeKeptExtras>()

        fun of(files: FileSystem): AimogeKeptExtras = synchronized(keepers) { keepers.getOrPut(files) { AimogeKeptExtras(files) } }

        /** Tests only: a keeper of its own over [files], as the next process has one. */
        @androidx.annotation.VisibleForTesting
        fun ofANewProcess(files: FileSystem): AimogeKeptExtras = AimogeKeptExtras(files).also { synchronized(keepers) { keepers[files] = it } }

        /** Tests only: lets the keepers of the test's file systems go. */
        @androidx.annotation.VisibleForTesting
        fun clearKeepers() {
            synchronized(keepers) { keepers.clear() }
        }

        /** [sent] on every file system in use (the app has one). */
        suspend fun sentEverywhere(pictures: List<SanitizedAttachment>) {
            synchronized(keepers) { keepers.values.toList() }.forEach { it.sent(pictures) }
        }

        private fun folderOf(form: String) = "$AIMOGE_KEPT_EXTRAS_DIRECTORY/${fnv1a64OfUtf16Units(form).hex16()}"

        private fun manifestOf(first: String, made: List<String>, pictures: List<SanitizedAttachment>): String = buildJsonObject {
            put("v", MANIFEST_VERSION)
            put("first", first)
            putJsonArray("pictures") {
                pictures.forEachIndexed { index, picture ->
                    addJsonObject {
                        put("file", made[index])
                        put("name", picture.fileName)
                        put("drawn", picture.isHandwriting)
                        put("size", picture.bytes.size)
                    }
                }
            }
        }.toString()

        /** Null when it is not one this app wrote whole: nothing of it is taken. */
        private fun parseManifest(text: String): Manifest? = try {
            val root: JsonObject = Json.parseToJsonElement(text).jsonObject
            val pictures = root.getValue("pictures").jsonArray.map { it.jsonObject }.map {
                KeptPicture(it.getValue("file").jsonPrimitive.content, it.getValue("name").jsonPrimitive.content,
                    it.getValue("drawn").jsonPrimitive.boolean, it.getValue("size").jsonPrimitive.int)
            }
            Manifest(root.getValue("first").jsonPrimitive.content, pictures).takeIf {
                root.getValue("v").jsonPrimitive.int == MANIFEST_VERSION && pictures.size in 0..AIMOGE_EXTRA_PICTURES_MAX &&
                    pictures.all { picture -> FILE_NAME.matches(picture.file) }
            }
        } catch (_: IllegalArgumentException) { // not JSON, or a value of another kind
            null
        } catch (_: NoSuchElementException) {
            null
        }
    }
}

/** How long kept pictures wait for their form. */
internal const val AIMOGE_KEPT_EXTRAS_DAYS = 30L

internal fun KeptExtrasAnswer.notice(): String? = when (this) {
    KeptExtrasAnswer.NothingToTell -> null
    is KeptExtrasAnswer.BroughtBack -> "2枚目からの画像も戻しました（合わせて${1 + count}枚）"
    KeptExtrasAnswer.Lost -> "2枚目からの画像は残っていませんでした。必要ならもう一度選んでください"
    KeptExtrasAnswer.NotRead -> "2枚目からの画像を今は読み込めませんでした。画面を開き直すと、もう一度読み込みます"
    KeptExtrasAnswer.NotKept -> "2枚目からの画像の控えを保存できませんでした。送信前にアプリが終了すると、選び直しが必要です"
}
