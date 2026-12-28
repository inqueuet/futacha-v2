package com.valoser.futacha.shared.ui.aimoge

import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.network.aimoge.AimogeMixRow
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.ui.board.mix.MixModePolicy
import com.valoser.futacha.shared.ui.ftutter.FtutterExtension
import com.valoser.futacha.shared.ui.ftutter.FtutterNgRule
import com.valoser.futacha.shared.ui.ftutter.FtutterNgType
import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList
import com.valoser.futacha.shared.ui.ftutter.encodeFtutterNgList
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_COMMON_NG_APPLY_STORAGE_KEY
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** 「板をまとめて見る」 leaves out what the mode's own screens leave out: by thread, word, regular expression and picture. */
class AimogeMixNgTest {
    private fun id(n: Int) = "01a1ec77-e5c3-77af-aa69-" + n.toString().padStart(12, '0')
    private fun url(n: Int, board: String = "aimg") = "https://nijiurachan.net/b/$board/thread/${id(n)}"
    private fun thread(n: Int, text: String, board: String = "aimg", archived: Boolean = false) =
        AimogeMixRow(id(n), board, id(n), url(n, board), text, "https://storage.nijiurachan.net/$n.webp", 3, archived = archived)
    private fun found(n: Int, seq: Int, text: String) =
        AimogeMixRow("p$n-$seq", "aimg", id(n), url(n), text, "https://storage.nijiurachan.net/$n-$seq.webp", null, postSeq = seq)

    /** Two live threads of two boards, an archived one, an opening post and two replies found. */
    private val rows = listOf(thread(1, "りんごのスレ"), thread(2, "みかんのスレ", "cat"), thread(3, "ぶどうの過去ログ", archived = true),
        found(4, 0, "りんごのスレ文"), found(1, 7, "りんごは <b> & 赤い"), found(5, 8, "すいか\n二行目"))
    private val all = rows.map { it.key }.toSet()

    private fun rule(kind: ClassicNgKind, value: String, scope: String = "*", regex: Boolean = false) = ClassicNgRule("$kind$value", kind, scope, value, 0L, isRegex = regex)
    private fun hidden(
        policy: MixModePolicy, rules: List<ClassicNgRule> = emptyList(), preferences: Map<String, String> = emptyMap(),
        catalogWords: List<String> = emptyList(), postWords: List<String> = emptyList(), phashes: Map<String, String> = emptyMap()
    ): Set<String> = runBlocking { all - aimogeMixRowsWithoutNg(rows, AimogeMixNgLists(policy, rules, preferences, catalogWords, postWords), phashes).map { it.key }.toSet() }

    private val own = MixModePolicy.entries - MixModePolicy.FTUTTER

    @Test fun withNoNgEveryRowStaysInItsOrder() {
        for (policy in MixModePolicy.entries) runBlocking {
            assertEquals(rows, aimogeMixRowsWithoutNg(rows, AimogeMixNgLists(policy, emptyList(), emptyMap(), emptyList(), emptyList()), emptyMap()), policy.name)
        }
    }

    @Test fun aHiddenThreadGoesWithTheRepliesFoundInIt() {
        for (policy in own) {
            assertEquals(setOf(id(1), "p1-7"), hidden(policy, listOf(rule(ClassicNgKind.CATALOG_REFUSE, url(1)))), policy.name)
            assertEquals(setOf(id(3)), hidden(policy, listOf(rule(ClassicNgKind.CATALOG_REFUSE, url(3)))), policy.name)
        }
        assertEquals(setOf(id(1), "p1-7"), hidden(MixModePolicy.FTUTTER, preferences = mapOf(FtutterKeys.HIDDEN_THREADS to encodeFtutterList(listOf(url(1))))))
    }

    @Test fun aWordForThreadsJudgesThreadsAndAWordForPostsJudgesFoundReplies() {
        for (policy in own) {
            assertEquals(setOf(id(1), "p4-0"), hidden(policy, listOf(rule(ClassicNgKind.CATALOG_IGNORE, "りんご"))), policy.name)
            assertEquals(setOf(id(2)), hidden(policy, listOf(rule(ClassicNgKind.CATALOG_IGNORE, "^み.+スレ$", regex = true))), policy.name)
            assertEquals(setOf("p1-7"), hidden(policy, listOf(rule(ClassicNgKind.THREAD_IGNORE, "りんご"))), policy.name)
            assertEquals(setOf("p1-7"), hidden(policy, listOf(rule(ClassicNgKind.THREAD_WORD, "<b> & 赤", regex = true))), policy.name)
            // A rule of one board or one thread stays there.
            assertEquals(emptySet(), hidden(policy, listOf(rule(ClassicNgKind.CATALOG_IGNORE, "りんご", compatBoardKey("https://nijiurachan.net/b/cat/")))), policy.name)
            assertEquals(setOf("p5-8"), hidden(policy, listOf(rule(ClassicNgKind.THREAD_IGNORE, "二行目", compatTabKey(url(5))), rule(ClassicNgKind.THREAD_IGNORE, "りんご", compatTabKey(url(5))))), policy.name)
        }
    }

    @Test fun theWordsEveryModeSharesCountWhereTheModeUsesThem() {
        for (policy in MixModePolicy.entries) {
            assertEquals(setOf(id(1), "p4-0"), hidden(policy, catalogWords = listOf("りんご")), policy.name)
            assertEquals(setOf("p1-7"), hidden(policy, postWords = listOf("りんご")), policy.name)
        }
        val off = mapOf(MixModePolicy.COMPAT to (TOSHIAKI_COMMON_NG_APPLY_STORAGE_KEY to "OFF"), MixModePolicy.FTUTTER to (FtutterExtension.COMMON_NG.key to "false"))
        for ((policy, switch) in off) assertEquals(emptySet(), hidden(policy, preferences = mapOf(switch), catalogWords = listOf("りんご"), postWords = listOf("りんご")), policy.name)
    }

    @Test fun theListOfFtutterCountsAsInEachMode() {
        val list = mapOf(FtutterKeys.NG_LIST to encodeFtutterNgList(listOf(FtutterNgRule("^みかん", FtutterNgType.TITLE.stored, isReg = true), FtutterNgRule("すい.", FtutterNgType.WORD.stored, isReg = true))))
        for (policy in listOf(MixModePolicy.FTUTTER, MixModePolicy.FUTABER)) assertEquals(setOf(id(2), "p5-8"), hidden(policy, preferences = list), policy.name)
        val plain = mapOf(FtutterKeys.NG_LIST to encodeFtutterNgList(listOf(FtutterNgRule("みかん", FtutterNgType.TITLE.stored), FtutterNgRule("すいか", FtutterNgType.WORD.stored))))
        for (policy in MixModePolicy.entries - MixModePolicy.FUTACHA) assertEquals(setOf(id(2), "p5-8"), hidden(policy, preferences = plain), policy.name)
    }

    @Test fun aPictureLikeOneRefusedHidesItsRow() {
        val hashes = mapOf(id(2) to "00000000000000ff", "p5-8" to "00000000000000ff", id(3) to "ffffffff00000000")
        for (policy in MixModePolicy.entries) {
            assertEquals(setOf(id(2)), hidden(policy, listOf(rule(ClassicNgKind.CATALOG_IMAGE_PHASH, "00000000000000fe")), phashes = hashes), policy.name)
            assertEquals(setOf("p5-8"), hidden(policy, listOf(rule(ClassicNgKind.THREAD_IMAGE_PHASH, "00000000000000fe")), phashes = hashes), policy.name)
        }
    }

    @Test fun theNgSwitchedOffHidesNothing() {
        val rules = listOf(rule(ClassicNgKind.CATALOG_IGNORE, "りんご"), rule(ClassicNgKind.THREAD_IGNORE, "すいか"), rule(ClassicNgKind.CATALOG_IMAGE_PHASH, "00000000000000ff"))
        val switches = mapOf("compat.catalog.NG機能" to "OFF", "compat.thread.threadNg" to "OFF")
        assertEquals(emptySet(), hidden(MixModePolicy.COMPAT, rules, switches, phashes = mapOf(id(2) to "00000000000000ff")))
    }
}
