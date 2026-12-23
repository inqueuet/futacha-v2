package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.network.NetworkException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FtutterRemoteNoticeTest {
    @Test
    fun delAndDeletionShowTheServersAnswerLikeTheOriginal() {
        assertEquals("<html><body>ok</body></html>", ftutterRemoteSuccessNotice(" <html><body>ok</body></html>\n"))
        val refused = IllegalStateException("wrapped", NetworkException("本人削除に失敗しました: 削除キーが違います",
            serverBody = "<html><body>削除キーが違います</body></html>"))
        assertEquals("<html><body>削除キーが違います</body></html>", ftutterRemoteFailureNotice(refused))
        assertEquals("x", ftutterRemoteFailureNotice(NetworkException("m (HTTP 500: x)", statusCode = 500, serverBody = "x")))
        // No answer (unreachable): our own reason.
        assertNull(ftutterRemoteFailureNotice(NetworkException("Failed to delete post: timeout")))
    }

    @Test
    fun aFailedSoudaneSaysOnlyFailedLikeTheOriginal() {
        assertEquals("失敗しました", ftutterSoudaneFailureNotice(FtutterSaidaneNotCountedException()))
        assertEquals("失敗しました", ftutterSoudaneFailureNotice(NetworkException("そうだね投票に失敗しました (HTTP 500: err)", statusCode = 500)))
        assertNull(ftutterSoudaneFailureNotice(NetworkException("Failed to vote saidane: offline")))
    }

    /** 届いたか分からない時は「失敗しました」と言わず、確かめる言葉の文（null）にする。 */
    @Test
    fun anActionThatMayHaveBeenAppliedIsNotToldAsFailed() {
        val unknown = com.valoser.futacha.shared.network.ActionResultUnknownException("そうだねの結果を確認できませんでした (HTTP 504)", statusCode = 504, serverBody = "")
        assertNull(ftutterSoudaneFailureNotice(IllegalStateException("wrapped", unknown)))
        assertNull(ftutterRemoteFailureNotice(IllegalStateException("wrapped", unknown)))
    }
}
