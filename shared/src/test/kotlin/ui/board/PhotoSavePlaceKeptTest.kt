package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.ui.WithTestLastingWork
import com.valoser.futacha.shared.ui.picker.AndroidPhotoLibrary
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/** 「次からも同じ所に保存する」 of the dialog: what is kept, when, and what the next press does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhotoSavePlaceKeptTest {
    @get:Rule val compose = createComposeRule()

    private val before = AndroidPhotoLibrary.appContext
    private val stored: SnapshotStateMap<String, String> = mutableStateMapOf()
    private val messages = mutableListOf<String>()
    private val files = mutableListOf<String>()
    private lateinit var save: (String, () -> Unit) -> Unit

    @Before fun phoneWithAGallery() = AndroidPhotoLibrary.install(ApplicationProvider.getApplicationContext())
    @After fun putBack() { AndroidPhotoLibrary.appContext = before }

    private fun store(write: (String, String) -> Unit): ClassicStore = java.lang.reflect.Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(ClassicStore::class.java)
    ) { _, method, arguments ->
        check(method.name == "savePreference") { method.name }
        write(arguments[0] as String, arguments[1] as String)
    } as ClassicStore

    private fun screen(store: ClassicStore?) = compose.setContent { WithTestLastingWork {
        save = rememberPhotoSaveDestination(null, null, stored.toMap(), store) { messages += it }
    } }

    private fun press(name: String) {
        compose.runOnIdle { save(name) { files += name } }
        compose.waitForIdle()
    }

    @Test fun aCheckedChoiceIsNotAskedAgainAndAnUncheckedOneIs() {
        screen(store { key, value -> stored[key] = value })
        press("1.jpg")
        compose.onNodeWithText("ファイルに保存").performClick()
        compose.waitForIdle()
        assertEquals(listOf("1.jpg"), files)
        assertEquals(emptyMap(), stored.toMap(), "nothing is kept unasked")

        press("2.jpg")
        assertEquals(listOf("1.jpg"), files, "it asks again")
        compose.onNodeWithText(PHOTO_SAVE_KEEP_LABEL).assertIsOff().performClick()
        compose.onNodeWithText("ファイルに保存").performClick()
        compose.waitForIdle()
        assertEquals(listOf("1.jpg", "2.jpg"), files)
        assertEquals(PhotoSavePlace.FILE, PhotoSavePlace.chosen(stored.toMap()))

        press("3.jpg")
        compose.onNodeWithText(PHOTO_SAVE_KEEP_LABEL).assertDoesNotExist()
        assertEquals(listOf("1.jpg", "2.jpg", "3.jpg"), files, "one press now saves")
        assertEquals(emptyList(), messages)
    }

    /** Closed without a choice, the check is worth nothing, and it is off for the next picture. */
    @Test fun aCheckWithoutAChoiceKeepsNothing() {
        screen(store { key, value -> stored[key] = value })
        press("1.jpg")
        compose.onNodeWithText(PHOTO_SAVE_KEEP_LABEL).performClick()
        compose.onNodeWithText("閉じる").performClick()
        press("2.jpg")
        compose.onNodeWithText(PHOTO_SAVE_KEEP_LABEL).assertIsOff()
        compose.onNodeWithText("ファイルに保存").performClick()
        compose.waitForIdle()
        assertEquals(emptyMap(), stored.toMap())
        assertEquals(listOf("2.jpg"), files)
    }

    /** The picture is saved all the same, and the person is told that the next one asks. */
    @Test fun aPlaceThatCannotBeWrittenIsToldAndStopsNoPicture() {
        screen(store { _, _ -> error("disk full") })
        press("1.jpg")
        compose.onNodeWithText(PHOTO_SAVE_KEEP_LABEL).performClick()
        compose.onNodeWithText("ファイルに保存").performClick()
        compose.waitForIdle()
        assertEquals(listOf("1.jpg"), files)
        assertEquals(listOf(PHOTO_SAVE_PLACE_NOT_KEPT), messages)
        press("2.jpg")
        compose.onNodeWithText(PHOTO_SAVE_KEEP_LABEL).assertIsOff()
    }

    @Test fun withoutTheSharedSettingsTheCheckIsNotOffered() {
        screen(store = null)
        press("1.jpg")
        compose.onNodeWithText("ファイルに保存").assertExists()
        compose.onNodeWithText(PHOTO_SAVE_KEEP_LABEL).assertDoesNotExist()
    }
}
