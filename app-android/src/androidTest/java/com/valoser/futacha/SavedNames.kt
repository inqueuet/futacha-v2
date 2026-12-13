package com.valoser.futacha

/**
 * The name a save is writing for, from the path it writes: a save writes under a hidden name of its own first
 * (`.<name>.partial-t<time>-<random>`) and only then names the file, so a fake that watches writes must tell what is
 * being saved by this name, never by the end of the path written (a ZIP's bytes go to `.x.zip.partial-…`).
 */
fun savedNameOf(writtenPath: String): String {
    val directory = writtenPath.substringBeforeLast('/', missingDelimiterValue = "")
    val file = writtenPath.substringAfterLast('/')
    val marker = file.indexOf(".partial-")
    val meant = if (file.startsWith(".") && marker > 1) file.substring(1, marker) else file
    return if (directory.isEmpty()) meant else "$directory/$meant"
}
