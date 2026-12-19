package com.valoser.futacha

import java.io.File
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Another app's HTML is drawn in a process of its own (`:saved_html`): its WebView keeps a data folder of its own, the
 * app's start-up returns there before any setting is opened, the viewer opens no store of the app's (a DataStore opened
 * from two processes can lose writes), and it asks the main process for the lock setting. A file the page refers to is
 * loaded only from the opened file's folder.
 */
class SavedHtmlProcessTest {
    private val pkg = "com.valoser.futacha"
    private val androidNs = "http://schemas.android.com/apk/res/android"

    private fun components(): List<org.w3c.dom.Element> {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val all = doc.getElementsByTagName("*")
        return (0 until all.length).map { all.item(it) as org.w3c.dom.Element }
            .filter { it.tagName in setOf("activity", "service", "provider", "receiver") }
    }

    private fun attr(e: org.w3c.dom.Element, name: String): String? = e.getAttributeNS(androidNs, name).takeIf { it.isNotEmpty() }

    /** Process → why it may run apart, and whether a WebView is drawn there (then it needs a data folder of its own). */
    private val processes = mapOf(
        ":ai" to (false to "the AI worker: no WebView"),
        SAVED_HTML_PROCESS to (true to "another app's HTML, away from the app's cookies, settings and database"),
    )

    @Test fun everyProcessOfTheManifestIsListedLightAndAWebViewOneHasItsOwnFolder() {
        val declared = components().mapNotNull { attr(it, "process") }.toSet()
        assertEquals(processes.keys, declared)
        for ((process, entry) in processes) {
            assertTrue(process, isLightweightWorkerProcessName(pkg, pkg + process))
            val suffix = savedHtmlWebViewSuffix(pkg, pkg + process)
            assertEquals(process, entry.first, suffix != null)
        }
        assertNull(savedHtmlWebViewSuffix(pkg, pkg))
        assertNull(savedHtmlWebViewSuffix(pkg, null))
        val viewer = components().single { attr(it, "name") == ".SavedHtmlViewerActivity" }
        assertEquals(SAVED_HTML_PROCESS, attr(viewer, "process"))
        val answer = components().single { attr(it, "name") == ".AppLockSetAnswerProvider" }
        assertEquals("false", attr(answer, "exported"))
        assertNull("the answer comes from the main process", attr(answer, "process"))
    }

    private val start = File("src/main/java/com/valoser/futacha/FutachaApplication.kt").readText()
        .substringAfter("override fun onCreate() {")

    @Test fun theStartSetsTheFolderFirstAndReturnsBeforeAnySetting() {
        assertTrue(startOrderHolds(start))
    }

    @Test fun theStartRuleFindsTheWrongOrders() {
        assertFalse(startOrderHolds("super.onCreate()\nWebView.setDataDirectorySuffix(s)\ninstallAll()\nif (processSuffix != null) {\nreturn\n}\nexperienceProfileStoreProvider.get()"))
        assertFalse(startOrderHolds("WebView.setDataDirectorySuffix(s)\nsuper.onCreate()\nexperienceProfileStoreProvider.get()\nif (processSuffix != null) {\nreturn\n}"))
    }

    private fun startOrderHolds(text: String): Boolean {
        val suffix = text.indexOf("setDataDirectorySuffix(")
        val superCreate = text.indexOf("super.onCreate()")
        val early = text.indexOf("if (processSuffix != null) {\n")
        val firstStore = listOf("experienceProfileStoreProvider.get()", "appStateStoreProvider.get()", "compatibilityStoreProvider.get()")
            .map { text.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: Int.MAX_VALUE
        return suffix in 0 until superCreate && early in 0 until firstStore && text.indexOf("return", early) < firstStore
    }

    /** What would open one of the app's stores, or be handed one by Hilt, in the viewer's process. */
    private val storeWords = Regex("""\b(AppStateStore|AndroidEntryPoint|dagger\.|getSharedPreferences|DataStore|RoomDatabase|CompatDatabases|AndroidExperienceProfileStore)\b""")

    @Test fun theViewerOpensNoStoreOfTheApp() {
        val viewer = File("src/main/java/com/valoser/futacha/SavedHtmlViewerActivity.kt").readText()
            .lines().joinToString("\n") { it.substringBefore("//") }
        assertEquals(emptyList<String>(), storeWords.findAll(viewer).map { it.value }.toList())
        assertTrue(viewer.contains("AppLockSetAnswerProvider.lockSetOrUnknown("))
        assertTrue(storeWords.containsMatchIn("@dagger.hilt.android.AndroidEntryPoint\nlateinit var s: dagger.Lazy<AppStateStore>"))
    }

    @Test fun aFileIsLoadedOnlyFromTheOpenedFilesFolder() {
        val root = Files.createTempDirectory("saved-html").toFile()
        try {
            val folder = File(root, "thread").apply { mkdirs() }
            val page = File(folder, "123.htm").apply { writeText("x") }
            val image = File(folder, "b/src/1.png").apply { parentFile.mkdirs(); writeText("x") }
            val sibling = File(root, "other/secret.html").apply { parentFile.mkdirs(); writeText("x") }
            val prefixTwin = File(root, "thread2/a.png").apply { parentFile.mkdirs(); writeText("x") }
            val link = File(folder, "link.png")
            Files.createSymbolicLink(link.toPath(), sibling.toPath())
            fun inside(target: File) = isInsideOpenedFolder(target.canonicalPath, page.canonicalPath)
            assertTrue(inside(image))
            assertFalse("a folder beside it", inside(sibling))
            assertFalse("a folder whose name starts the same", inside(prefixTwin))
            assertFalse("up and out", inside(File(folder, "../other/secret.html")))
            assertFalse("a link out of the folder", inside(link))
            assertFalse("the page's folder itself is no file", isInsideOpenedFolder(folder.canonicalPath, page.canonicalPath))
            assertFalse("no folder", isInsideOpenedFolder("/a.png", "page.htm"))
        } finally {
            root.deleteRecursively()
        }
    }
}
