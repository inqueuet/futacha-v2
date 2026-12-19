package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.takeCharacters

/**
 * The first [count] user-perceived characters of [text], like reference app 18-20's TextClip.take
 * (BreakIterator.getCharacterInstance): the shared cut (TextCut.kt), counting characters as a person counts them.
 */
internal fun toshiakiTakeCharacters(text: String?, count: Int): String = takeCharacters(text, count)
