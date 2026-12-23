package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.classicImagePhashCachePreferenceKey
import com.valoser.futacha.shared.model.PostAttachment
import com.valoser.futacha.shared.model.QuoteReference
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * What the gallery, the viewer and a picture opened from a link show of a thread: one decision, with every file of a post
 * looked at, and the chain started from every hidden post, also from one hidden for its picture.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ToshiakiShownMediaTest {
    private val ng = "0000000000000000"
    private val other = "ffffffffffffffff"
    private val url = "https://may.2chan.net/b/res/100.htm"
    private val tab = ClassicTab("tab-100", url, url, "board-may", "may", "100", "題", insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1)
    private fun picture(name: String) = "https://may.2chan.net/b/src/$name.jpg"
    private fun rule(kind: ClassicNgKind, value: String) = ClassicNgRule("$kind", kind, "*", value, 0L)
    private val lookAlike = rule(ClassicNgKind.THREAD_IMAGE_PHASH, ng)

    private fun post(position: Int, vararg names: String, quotes: String? = null, body: String = "本文") = ClassicPostSnapshot(
        position = position, postNo = "${100 + position}", timestamp = "", messageHtml = body, imageUrl = names.firstOrNull()?.let(::picture),
        attachments = names.map { PostAttachment(picture(it)) },
        quoteReferences = quotes?.let { listOf(QuoteReference(">>$it", listOf(it))) }.orEmpty(), quoteReferencesParsed = true
    )

    private fun store(hashes: Map<String, String>) = Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, arguments ->
        when (method.name) {
            "loadImagePhashes" -> hashes.filterKeys { it in arguments[0] as Collection<*> }
            else -> error("Unexpected store method: ${method.name}")
        }
    } as ClassicStore

    private fun shown(posts: List<ClassicPostSnapshot>, rules: List<ClassicNgRule>, alike: Set<String> = emptySet(), hideNg: Boolean = true,
        chain: Boolean = false, direct: ClassicPostSnapshot? = null): List<Pair<String, String?>> = runBlocking {
        val hashes = posts.flatMap { it.attachments }.map { it.url }.associate { address ->
            classicImagePhashCachePreferenceKey(address) to if (address.substringAfterLast('/').substringBefore('.') in alike) ng else other
        }
        var last = emptyList<ClassicPostSnapshot>()
        collectToshiakiShownMedia(null, store(hashes), posts, ToshiakiMediaRules(tab, rules, emptyList(), 0, hideNg, chain, null), direct) { last = it }
        last.map { it.postNo to it.imageUrl?.substringAfterLast('/')?.substringBefore('.') }
    }

    @Test fun eachFileOfAPostIsJudgedAndItsOthersStay() {
        val posts = listOf(post(0, "a1", "a2", "a3"), post(1, "b1"))
        for (bad in listOf("a1", "a2", "a3")) {
            val expected = listOf("100" to "a1", "100" to "a2", "100" to "a3", "101" to "b1").filter { it.second != bad }
            assertEquals(expected, shown(posts, listOf(lookAlike), alike = setOf(bad)), "$bad looks like the registered one")
            assertEquals(expected, shown(posts, listOf(rule(ClassicNgKind.THREAD_IMAGE, picture(bad)))), "$bad is named by its address")
        }
    }

    /** The thread hides a reply to a reply of a hidden post; its picture was still in the gallery when the first was hidden for its picture. */
    @Test fun theChainStartsFromEveryKindOfHiddenPost() {
        val posts = listOf(post(0, "op"), post(1, "bad", "bad2"), post(2, "reply", quotes = "101"), post(3, "second", quotes = "102"), post(4, "free"))
        val kinds = mapOf(
            "a word" to (listOf(rule(ClassicNgKind.THREAD_WORD, "嫌い")) to emptySet<String>()),
            "an address" to (listOf(rule(ClassicNgKind.THREAD_IMAGE, picture("bad"))) to emptySet()),
            "a look-alike" to (listOf(lookAlike) to setOf("bad")),
            "a look-alike 2nd file" to (listOf(lookAlike) to setOf("bad2")),
        )
        for ((name, kind) in kinds) {
            val list = if (name == "a word") posts.map { if (it.postNo == "101") it.copy(messageHtml = "嫌い") else it } else posts
            val chained = shown(list, kind.first, kind.second, chain = true).map { it.first }.toSet()
            assertEquals(emptySet(), chained intersect setOf("102", "103"), "$name: the replies are hidden in the thread")
            assertEquals(true, chained.containsAll(listOf("100", "104")), name)
            val unchained = shown(list, kind.first, kind.second, chain = false).map { it.first }.toSet()
            assertEquals(true, unchained.containsAll(listOf("102", "103")), "$name: with 連鎖NG off")
            val shownAnyway = shown(list, kind.first, kind.second, hideNg = false, chain = true).map { it.first }.toSet()
            assertEquals(true, shownAnyway.containsAll(listOf("102", "103")), "$name: with NGレスの画像を隠す off")
        }
    }

    /** One picture opened from a link of a post goes by the same rules as the lists. */
    @Test fun aPictureOpenedFromALinkIsJudgedLikeTheList() {
        val posts = listOf(post(0, "op"), post(1, "bad"), post(2, "reply", quotes = "101"))
        fun direct(postNo: String) = ClassicPostSnapshot(position = 2, postNo = postNo, timestamp = "", messageHtml = "", imageUrl = picture("linked"), mediaKey = "direct::x")
        fun open(postNo: String, rules: List<ClassicNgRule>, chain: Boolean) = shown(posts, rules, alike = setOf("bad"), chain = chain, direct = direct(postNo)).size
        assertEquals(1, open("102", emptyList(), chain = true))
        assertEquals(0, open("102", listOf(lookAlike), chain = true), "its post is hidden by the chain")
        assertEquals(1, open("102", listOf(lookAlike), chain = false))
        assertEquals(0, open("102", listOf(rule(ClassicNgKind.THREAD_IMAGE, picture("linked"))), chain = false))
    }
}
