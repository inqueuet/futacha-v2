package com.valoser.futacha.shared.util

/** Example-board media are packaged samples, never network requests. */
private val tutorialImageUrl = Regex("^https?://(?:www\\.)?example\\.com/(?:b/(?:src|thumb)|t/cat)/[0-9]+s?\\.(?:png|jpg|webp)$",
        RegexOption.IGNORE_CASE)

internal fun isTutorialImageUrl(url: String): Boolean = tutorialImageUrl.matches(url)
