package com.valoser.futacha.shared.site

/*
 * Futaba, ふたボード and Futaba's archives keep two thumbnails of a picture under one file name: `/cat/` (50px, which their
 * catalogs and lists name) and `/thumb/` (250px). Every reader of a catalog or a list gives [largeThumbnailUrl], and only
 * the settings that save traffic go back to [smallThumbnailUrl]. The two folders are named nowhere else
 * (ThumbnailMeaningArchitectureTest): a reader that gave the address as the page had it showed 50px stretched and blurred.
 */

private const val SMALL_FOLDER = "/cat/"
private const val LARGE_FOLDER = "/thumb/"
private const val ORIGINAL_FOLDER = "/src/"

/** The 250px thumbnail of the picture [url] names. An address of neither folder stays as it is. */
internal fun largeThumbnailUrl(url: String): String = url.replace(SMALL_FOLDER, LARGE_FOLDER)

/** The 50px thumbnail of the picture [url] names, for the settings that save traffic. */
internal fun smallThumbnailUrl(url: String): String = url.replace(LARGE_FOLDER, SMALL_FOLDER)

/** [url] in the folder of the originals; the file name is still the thumbnail's. */
internal fun inOriginalFolder(url: String): String = url.replace(LARGE_FOLDER, ORIGINAL_FOLDER)

internal fun isLargeThumbnailUrl(url: String): Boolean = LARGE_FOLDER in url
