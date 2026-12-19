package com.valoser.futacha.shared.classic.ftutter

/** 文字列のリストの保存形式（改行区切り）。 */
internal fun encodeFtutterList(values: List<String>): String = values.joinToString("\n")

internal fun decodeFtutterList(raw: String?): List<String>? =
    raw?.takeIf { it.isNotEmpty() }?.split("\n")

/** The list's lines: every line is a row as it is, so it always reads whole. */
internal fun readFtutterList(raw: String?): com.valoser.futacha.shared.classic.StoredListRead<String> =
    com.valoser.futacha.shared.classic.StoredListRead.Whole(decodeFtutterList(raw).orEmpty())
