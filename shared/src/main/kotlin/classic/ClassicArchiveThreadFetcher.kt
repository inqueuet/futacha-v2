package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.parser.normalizeFutabaArchiveApuViewLabelHtml

internal fun normalizeCompatArchiveApuViewLabelHtml(messageHtml: String): String =
    normalizeFutabaArchiveApuViewLabelHtml(messageHtml)
