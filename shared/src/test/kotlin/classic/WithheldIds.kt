package com.valoser.futacha.shared.classic

/** For the tests of what the AI services are given: the posts kept back, with no picture rule. */
internal fun withheldIds(ids: Set<String> = emptySet()): WithheldPosts =
    requireNotNull(WithheldPosts.from(ids, null, PictureNgInput(emptyList<Any>(), emptyList(), 0), chain = false))
