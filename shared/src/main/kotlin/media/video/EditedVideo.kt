package com.valoser.futacha.shared.media.video

import com.valoser.futacha.shared.util.LocalNewFile
import java.io.File

/**
 * The video an export wrote, in the work folder of its source. Only the part that makes the file ([reserve]) and the
 * kept edit that names it again ([keptIn]) make one, so [saveEditedVideo] takes what an export made and nothing asks a
 * name's shape: a pattern written beside the save no longer matched the names the export came to make, and no edited
 * video could be saved.
 */
internal class EditedVideo private constructor(val path: String) {
    val name: String get() = path.substringAfterLast('/')
    val folder: String get() = path.substringBeforeLast('/')

    override fun equals(other: Any?): Boolean = other is EditedVideo && other.path == path
    override fun hashCode(): Int = path.hashCode()
    override fun toString(): String = "EditedVideo($name)"

    companion object {
        const val EXTENSION = ".mp4"

        /** An empty file of its own in [folder] for the encoder to fill, under a name no other file has. */
        fun reserve(folder: File, nowMillis: Long): EditedVideo =
            EditedVideo(LocalNewFile.reserve(folder, "edited-$nowMillis", EXTENSION).path)

        /** The export result [name] kept with the edit in [folder]; null when it is no name of a video in it. */
        fun keptIn(folder: String, name: String): EditedVideo? =
            if ('/' in name || !name.endsWith(EXTENSION) || name.length == EXTENSION.length) null
            else EditedVideo("${folder.trimEnd('/')}/$name")
    }
}
