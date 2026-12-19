package com.valoser.futacha.shared.util

import java.io.File
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlin.random.Random

/**
 * New files in a local folder (a [File], not a [FileSystem] path) that never take the place of one that is there. A name
 * made from the time (and a random part) is only a hint: two saves in one millisecond, or a clock set back, give the same
 * name, and a plain write would replace the earlier file (a picture still in use, a rescued copy). Each name is made in
 * one step that fails when the name is taken; the names tried are [stem][extension], [stem]-2[extension] … then
 * [stem]-w<random>[extension]. [extension] includes its dot ("" for none).
 */
internal object LocalNewFile {
    private const val NUMBERED_TRIES = 8
    private const val OWN_NAME_TRIES = 8

    private fun names(stem: String, extension: String): Sequence<String> =
        sequenceOf("$stem$extension") +
            (2..NUMBERED_TRIES).asSequence().map { "$stem-$it$extension" } +
            generateSequence { "$stem-w${Random.nextLong().toULong().toString(36)}$extension" }.take(OWN_NAME_TRIES)

    /** Makes an empty file under the first free name and returns it (another writer, such as an encoder, fills it). */
    fun reserve(folder: File, stem: String, extension: String): File {
        names(stem, extension).forEach { name ->
            val file = File(folder, name)
            try {
                Files.createFile(file.toPath())
                return file
            } catch (_: FileAlreadyExistsException) {
                // taken: the next name
            }
        }
        error("no free name for $stem$extension in $folder")
    }

    /**
     * Makes a file under the first free name and writes [write] into that very file (opened as it is made, never looked
     * up again by its name), synced to the disk. A failed write removes the file this call made, then the failure goes on.
     */
    fun write(folder: File, stem: String, extension: String, write: (OutputStream) -> Unit): File {
        names(stem, extension).forEach { name ->
            val file = File(folder, name)
            val channel = try {
                FileChannel.open(file.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            } catch (_: FileAlreadyExistsException) {
                return@forEach
            }
            try {
                channel.use { opened ->
                    write(Channels.newOutputStream(opened))
                    opened.force(true)
                }
            } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // any failure removes what this call made
                if (!file.delete()) failure.addSuppressed(IllegalStateException("the new file could not be removed"))
                throw failure
            }
            return file
        }
        error("no free name for $stem$extension in $folder")
    }

    /**
     * The first of [prefix] and [prefix] with random letters after it under which none of [names] is in [folder]: a set
     * of files moved aside together keeps one prefix, and an earlier set of the same time (a clock set back) keeps its own.
     * Only for the app's own folders, where nothing else makes files meanwhile; the move itself refuses a taken name too.
     */
    fun freePrefix(folder: File, prefix: String, names: List<String>): String {
        val tries = sequenceOf(prefix) + generateSequence {
            val own = "w" + Random.nextLong().toULong().toString(36)
            if (prefix.endsWith('-')) "$prefix$own-" else "$prefix-$own"
        }.take(OWN_NAME_TRIES)
        return tries.firstOrNull { candidate -> names.none { File(folder, candidate + it).exists() } }
            ?: error("no free name for $prefix in $folder")
    }

    /**
     * Moves [from] to [to] only where no file is: false when one is (nothing moved). A missing folder throws
     * [java.nio.file.NoSuchFileException]; another failure throws as it is.
     */
    fun moveIfAbsent(from: File, to: File): Boolean = try {
        Files.move(from.toPath(), to.toPath())
        true
    } catch (_: FileAlreadyExistsException) {
        false
    }
}
