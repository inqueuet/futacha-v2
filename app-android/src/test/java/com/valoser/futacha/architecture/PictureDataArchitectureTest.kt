package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whoever builds an `ImageData` says whether it is a drawing. Left out, it was "no": a kept drawing came back as a photo
 * and a board that takes only drawings refused it. (Tests may leave it out: the default is theirs.)
 */
class PictureDataArchitectureTest {
    @Test fun everyPictureBuiltSaysWhetherItIsADrawing() {
        val built = ProductionCode.files.filter { it.extension == "kt" }.flatMap { file ->
            pictures(blankCommentsAndStrings(file.text)).map { file.nameWithExtension to it }
        }
        assertTrue("the pictures were found: ${built.size}", built.size >= 12)
        assertEquals(emptyList<String>(), built.filterNot { "isHandwriting" in it.second }.map { it.first })
    }

    @Test fun theRuleFindsTheEarlierCode() {
        assertEquals(listOf("(bytes, name)"), pictures("Kept(ImageData(bytes, name), document)"))
        assertEquals(emptyList<String>(), pictures("data class ImageData(val bytes: ByteArray); fun currentImageData() = 1; clipboardImageData(bytes)"))
    }

    private fun pictures(code: String): List<String> = Regex("""(?<![\w])(?<!class )ImageData\(""").findAll(code).map { call ->
        var depth = 0
        var end = call.range.last
        while (end < code.length) {
            if (code[end] == '(') depth++ else if (code[end] == ')' && --depth == 0) break
            end++
        }
        code.substring(call.range.last, minOf(end + 1, code.length))
    }.toList()
}
