package com.valoser.futacha.shared.service

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Every link of a saved page to a media file names the file where the save put it, however the page wrote the address.
 * A video linked relatively (as Futaba writes it) was named in src/, and its file is in videos/.
 */
class SavedPageLinksTest {
    private val names = listOf("1.jpg", "2.png", "3.gif", "4.webm", "5.mp4", "6.webp")

    @Test fun everyLinkNamesTheFileTheSaveWrote() {
        var tried = 0
        for (name in names) for (saved in listOf(true, false)) {
            val extension = name.substringAfterLast('.')
            val path = buildThreadSaveRelativePath("b", resolveThreadSaveFileType(ThreadSaveMediaRequestType.FULL_IMAGE, extension), name)
            val thumb = name.replace(".$extension", "s.jpg")
            val map = if (saved) mapOf("https://may.2chan.net/b/src/$name" to path, "https://may.2chan.net/b/thumb/$thumb" to "b/thumb/$thumb") else emptyMap()
            for (prefix in listOf("https://may.2chan.net", "//may.2chan.net", "")) {
                val page = """<a href="$prefix/b/src/$name"><img src="$prefix/b/thumb/$thumb"></a>"""
                assertEquals("""<a href="$path"><img src="b/thumb/$thumb"></a>""", replaceSavedMediaPaths(page, "b", map), "$prefix $name $saved")
                tried++
            }
        }
        assertEquals(36, tried)
    }

    @Test fun aFileSavedUnderAnotherNameIsLinkedByTheNameItHas() {
        val map = mapOf("https://may.2chan.net/b/src/7.jpg?x=1" to "b/src/7_2.jpg")
        assertEquals("""<a href="b/src/7_2.jpg">""", replaceSavedMediaPaths("""<a href="/b/src/7.jpg">""", "b", map))
    }
}
