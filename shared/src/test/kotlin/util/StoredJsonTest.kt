package com.valoser.futacha.shared.util

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class StoredJsonTest {
    @Serializable private data class Format(val version: Int, val items: List<Item>)
    @Serializable private data class Item(val id: String, val name: String = "")

    private val json = Json { ignoreUnknownKeys = true }

    @Test fun aKeyTwiceInOneObjectIsFoundInEitherOrderAndAtAnyDepth() {
        for (text in listOf(
            """{"version":2,"version":1,"items":[]}""",
            """{"version":1,"version":2,"items":[]}""",
            """{"version":1,"items":[],"items":[{"id":"a"}]}""",
            """{"version":1,"items":[{"id":"a","id":"b"}]}""",
            """{"version":1,"items":[{"id":"a"},{"id":"b","name":"x","name":"y"}]}""",
            """{"version":1,"\u0076ersion":2,"items":[]}""",
            """{ "version" : 1 , "version" : 1 , "items" : [] }""",
        )) {
            assertFailsWith<RepeatedJsonKeyException>(text) { json.decodeStored<Format>(text) }
            assertFailsWith<SerializationException>(text) { json.decodeStored(Format.serializer(), text) }
        }
    }

    @Test fun theSameKeyInDifferentObjectsAndKeyLikeTextAreNotRepeats() {
        for (text in listOf(
            """{"version":1,"items":[{"id":"a"},{"id":"b"}]}""",
            """{"version":1,"items":[{"id":"version","name":"version"}]}""",
            """{"version":1,"items":[{"id":"{\"id\":1,\"id\":2}","name":"[,]"}]}""",
            """{"version":1,"items":[{"id":"a\\","name":"b"}]}""",
        )) {
            assertNull(firstRepeatedJsonKey(text), text)
            json.decodeStored<Format>(text)
        }
        assertEquals(Format(1, listOf(Item("a"), Item("b"))), json.decodeStored<Format>("""{"version":1,"items":[{"id":"a"},{"id":"b"}]}"""))
    }

    @Test fun textThatIsNotJsonFailsAsBefore() {
        for (text in listOf("", "{", "{\"version\":1,\"items\":[", "\"open")) {
            assertFailsWith<SerializationException>(text) { json.decodeStored<Format>(text) }
        }
    }
}
