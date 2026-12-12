package compat

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.service.SavedMediaFile
import com.valoser.futacha.shared.service.SavedMediaType
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiGalleryBatchSaveFormat
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiResultMessageState
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiSaveResultAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CompatResultMessageStateTest {
    private val saved = SavedMediaFile("a.jpg", "a.jpg", SavedMediaType.IMAGE, 1L, 0L)

    @Test
    fun aLaterMessageDropsTheSaveResultsShareAction() {
        val state = ToshiakiResultMessageState()
        var message by state
        message = "保存しました"
        state.attach(ToshiakiSaveResultAction.Share(saved, SaveLocation.Path("dir")))
        assertEquals(ToshiakiSaveResultAction.Share(saved, SaveLocation.Path("dir")), state.action)

        message = "URLをコピーしました"
        assertEquals("URLをコピーしました", message)
        assertNull(state.action)
    }

    @Test
    fun dismissingTheMessageDropsTheRetryActionForTheNextMessage() {
        val state = ToshiakiResultMessageState()
        var message by state
        message = "2件失敗しました"
        state.attach(ToshiakiSaveResultAction.RetryFailed(ToshiakiGalleryBatchSaveFormat.ZIP, setOf("a")))
        message = null
        assertNull(state.action)

        message = "画像検索結果のURLが不正です"
        assertNull(state.action)
    }

    @Test
    fun anActionIsNeverAttachedWithoutItsMessage() {
        val state = ToshiakiResultMessageState()
        state.attach(ToshiakiSaveResultAction.Share(saved, null))
        assertNull(state.action)
        state.show(null, ToshiakiSaveResultAction.Share(saved, null))
        assertNull(state.action)
        state.show("保存しました", ToshiakiSaveResultAction.Share(saved, null))
        assertEquals(ToshiakiSaveResultAction.Share(saved, null), state.action)
    }
}
