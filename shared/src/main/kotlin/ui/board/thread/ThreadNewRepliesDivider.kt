package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiNewRepliesDivider

@Composable
internal fun ThreadNewRepliesDivider(count: Int) {
    ToshiakiNewRepliesDivider(count, Modifier.testTag("thread-new-replies-divider"))
}
