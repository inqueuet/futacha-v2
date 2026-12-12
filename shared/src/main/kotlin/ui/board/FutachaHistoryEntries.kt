package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.ui.toshiaki.*

internal fun ClassicTab.toFutachaHistoryEntry(): ThreadHistoryEntry = ThreadHistoryEntry(
    threadId = threadNo, boardId = boardKey, boardName = boardName, boardUrl = originalUrl,
    title = title, titleImageUrl = thumbnailUrl.orEmpty(), replyCount = replyCount,
    lastVisitedEpochMillis = contentUpdatedAtEpochMillis
)
