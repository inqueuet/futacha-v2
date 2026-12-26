package com.valoser.futacha.shared.ui.board.thread



internal const val THREAD_SCREEN_TAG = "ThreadScreen"

internal const val THREAD_ACTION_LOG_TAG = "ThreadActions"

internal const val DEFAULT_DEL_REASON_CODE = "110"

internal const val AUTO_SAVE_INTERVAL_MS = 60_000L

// Match the reference foreground-save protection window. A 15-minute ceiling
// aborts legitimate 1000-reply image/video saves on slower storage or networks.
internal const val THREAD_MANUAL_SAVE_TIMEOUT_MS = 3 * 60 * 60_000L

/** How long the save of one picture or video may bring nothing; a large video over a slow line takes longer in all. */
internal const val THREAD_SINGLE_MEDIA_SAVE_TIMEOUT_MS = 150_000L

internal const val THREAD_REMOTE_LOAD_TIMEOUT_MS = 75_000L

// The board is asked only after this device's own copy was looked for. Only a guard against a store that never answers: at
// 500 ms a slow phone never showed the copy of a long thread, and once the thread had fallen there was nothing else.
internal const val THREAD_LOCAL_STALE_LOAD_TIMEOUT_MS = 10_000L

internal const val THREAD_AUTO_SAVE_TAG = "ThreadAutoSave"

// R-2a: reading the local copy of a 300-1000 reply thread can take well over 5 s on a slow SAF folder; this is
// only a guard against a provider that never answers. On 404/410 it runs next to the archive lookup.
internal const val OFFLINE_FALLBACK_TIMEOUT_MS = 60_000L

internal const val THREAD_SEARCH_DEBOUNCE_MILLIS = 180L

internal const val THREAD_FILTER_DEBOUNCE_MILLIS = 120L

internal const val THREAD_FILTER_CACHE_MAX_ENTRIES = 8

internal const val ACTION_BUSY_NOTICE_INTERVAL_MS = 1_000L

internal fun resolveThreadDebouncedSearchQuery(query: String): String {
    return query.trim()
}

internal fun resolveThreadSearchDebounceMillis(query: String): Long {
    return if (query.isEmpty()) 0L else THREAD_SEARCH_DEBOUNCE_MILLIS
}
