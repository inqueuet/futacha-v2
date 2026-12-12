package com.valoser.futacha.shared.media.edit

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.writeNewFile
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal suspend fun saveEditedImage(
    fileSystem: FileSystem, location: SaveLocation, image: ImageData, validate: () -> Unit
): String {
    require(image.fileName.matches(Regex("edited-[0-9]+-[a-z0-9]+\\.jpg")))
    // Written as a new file: a failure removes only what this save wrote, never a file of the same name that is there.
    var written: String? = null
    var complete = false
    try {
        validate()
        fileSystem.createDirectory(location, "edited_images").getOrThrow()
        val stem = image.fileName.removeSuffix(".jpg")
        written = "edited_images/" + fileSystem.writeNewFile(location, "edited_images", stem, "jpg", listOf(image.fileName)) { sink ->
            sink.write(image.bytes, 0, image.bytes.size)
        }.substringAfterLast('/')
        currentCoroutineContext().ensureActive(); validate()
        complete = true
        return written
    } finally {
        val own = written
        if (!complete && own != null) withContext(NonCancellable) { fileSystem.delete(location, own) }
    }
}
