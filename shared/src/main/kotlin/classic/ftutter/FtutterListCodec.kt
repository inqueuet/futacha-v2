package com.valoser.futacha.shared.classic.ftutter

/** 文字列のリストの保存形式（改行区切り）。 */
internal fun encodeFtutterList(values: List<String>): String = values.joinToString("\n")

internal fun decodeFtutterList(raw: String?): List<String>? =
    raw?.takeIf { it.isNotEmpty() }?.split("\n")
