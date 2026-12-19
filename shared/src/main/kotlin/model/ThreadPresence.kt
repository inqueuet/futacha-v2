package com.valoser.futacha.shared.model

/**
 * What a probe of a thread's page found. A thread is [GONE] only when the server said so (404 or 410, or the site's own
 * answer); a failure, a timeout, a busy server (429, 503) or a probe never made is [UNKNOWN], which nothing may read as
 * gone. Two Booleans with opposite meanings used to stand for this, and "not alive" from a failed probe was read as
 * deleted (the catalog recorded threads as 削除 on a 503).
 */
enum class ThreadPresence { ALIVE, GONE, UNKNOWN }
