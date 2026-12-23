package com.valoser.futacha.shared.ui.ftutter

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Phase 14 stage 4 (11-4): what [parseFtutterPreferencesXml] reads from a SharedPreferences file as Android writes
 * it. Escapes, an empty string, the list and double prefixes, the old Base64 list (not read, and kept as unreadable so it is told), numbers, booleans, a name
 * with an escaped quote, and a file cut short. `&#10;`, `&#9;` and `&#13;` (also hex, also with leading zeros) are read as
 * an XML parser reads them: the real character (owner's answer, 2026-12-10). An escaped `&amp;#10;` stays as text.
 */
class FtutterPreferencesXmlPinTest {
    private val list = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBhIGxpc3Qu"
    private val double = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBEb3VibGUu"

    private val xml = """<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="flutter.deleteKey">a&amp;b &lt;c&gt; &quot;d&quot; &#10;e&#x9;f&#013;g &amp;#10; &#1;</string>
    <string name="flutter.empty"></string>
    <boolean name="flutter.useGesture" value="false" />
    <boolean name="flutter.isTree" value="true" />
    <long name="flutter.mainColor" value="4286578688" />
    <int name="flutter.count" value="12" />
    <float name="flutter.ratio" value="0.25" />
    <string name="flutter.privacyThread">${double}0.5</string>
    <string name="flutter.ngList">$list!["荒らし","a\"b"]</string>
    <string name="flutter.oldList">${list}AAAA</string>
    <string name="flutter.q&quot;name">値</string>
    <string name="noPrefix">そのまま</string>
    <string name="flutter.multi">一行目
二行目</string>
</map>
"""

    @Test fun readsEveryKindAsBefore() {
        val expected = linkedMapOf(
            // Newline, tab and carriage return come back as characters, as an XML parser gives them; an escaped
            // `&amp;#10;` is the text `&#10;`; any other control character reference (not allowed in XML) stays as written.
            "deleteKey" to FtutterPrefValue.Text("a&b <c> \"d\" \ne\tf\rg &#10; &#1;"),
            "empty" to FtutterPrefValue.Text(""),
            "useGesture" to FtutterPrefValue.Bool(false),
            "isTree" to FtutterPrefValue.Bool(true),
            "mainColor" to FtutterPrefValue.Number("4286578688"),
            "count" to FtutterPrefValue.Number("12"),
            "ratio" to FtutterPrefValue.Number("0.25"),
            "privacyThread" to FtutterPrefValue.Number("0.5"),
            "ngList" to FtutterPrefValue.Texts(listOf("荒らし", "a\"b")),
            "oldList" to FtutterPrefValue.UnreadableList,
            "q\"name" to FtutterPrefValue.Text("値"),
            "noPrefix" to FtutterPrefValue.Text("そのまま"),
            "multi" to FtutterPrefValue.Text("一行目\n二行目"),
        )
        val parsed = parseFtutterPreferencesXml(xml)
        assertEquals(expected.toList(), parsed.toList())
    }

    @Test fun aListThatCannotBeReadIsToldAndNeverTakenForNoList() {
        for (broken in listOf("${list}AAAA", "$list!not json", "$list!{}")) {
            val prefs = parseFtutterPreferencesXml("""<map><string name="flutter.ngList">$broken</string></map>""")
            val plan = ftutterBackupPlan(prefs, emptyList(), emptyList(), emptyMap(), now = 1L)
            assertEquals(1, plan.skipped.lists, broken)
            assertEquals(true, "読めない形式の一覧 1件" in plan.summary, plan.summary)
        }
    }

    /** One name twice: the same value is one, different ones are neither, and another library's name takes no part. */
    @Test fun aNameWithTwoValuesIsNeitherOfThem() {
        fun read(vararg rows: Pair<String, String>) = parseFtutterPreferencesXml(rows.joinToString("", "<map>", "</map>") { (name, value) ->
            """<string name="$name">$value</string>"""
        })["deleteKey"]
        assertEquals(FtutterPrefValue.Text("a"), read("flutter.deleteKey" to "a", "flutter.deleteKey" to "a"))
        assertEquals(FtutterPrefValue.Conflicting, read("flutter.deleteKey" to "a", "flutter.deleteKey" to "b"))
        assertEquals(FtutterPrefValue.Conflicting, read("flutter.deleteKey" to "a", "flutter.deleteKey" to "b", "flutter.deleteKey" to "a"))
        assertEquals(FtutterPrefValue.Conflicting, read("flutter.deleteKey" to "$list!broken", "flutter.deleteKey" to "b"))
        assertEquals(FtutterPrefValue.Text("a"), read("flutter.deleteKey" to "a", "deleteKey" to "b"))
        assertEquals(FtutterPrefValue.Text("a"), read("deleteKey" to "b", "flutter.deleteKey" to "a"))
        val plan = ftutterBackupPlan(mapOf("deleteKey" to FtutterPrefValue.Conflicting), emptyList(), emptyList(), emptyMap(), now = 1L)
        assertEquals(0, plan.settingCount)
        assertEquals(true, "同じ名前で値が違う設定 1件" in plan.summary, plan.summary)
    }

    @Test fun aFileCutShortKeepsWhatCameBefore() {
        val cut = xml.substring(0, xml.indexOf("<string name=\"flutter.privacyThread\"") + 30)
        assertEquals(
            listOf("deleteKey", "empty", "useGesture", "isTree", "mainColor", "count", "ratio"),
            parseFtutterPreferencesXml(cut).keys.toList(),
        )
    }
}
