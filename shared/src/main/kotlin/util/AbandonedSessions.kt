package com.valoser.futacha.shared.util

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The folders of work sessions under one app-private root (a photo export, a video edit), each removed in its own
 * `finally`. A `finally` never runs when the process is killed, so the folders of an earlier process stay behind; the
 * first session of this process removes every one of them before it makes its own. No session of this process is
 * there yet then, so nothing in use is removed, and later sessions of this process never sweep again.
 *
 * A folder that cannot be listed removes nothing and the session goes on; a folder that cannot be removed is logged
 * and tried again in the next process. The one instance per root lives as long as the process ([forProcess]); a test
 * makes its own, as a new process.
 */
internal class AbandonedSessions(private val tag: String, private val isSession: (String) -> Boolean) {
    private val sweeping = Mutex()
    private val swept = mutableSetOf<String>()

    /** Removes the sessions of earlier processes under [root], once per root in this process; then [makeSession] runs. */
    suspend fun <T> beforeFirstSession(fileSystem: FileSystem, root: String, makeSession: suspend () -> T): T {
        sweeping.withLock {
            val key = fileSystem.resolveAbsolutePath(root).trimEnd('/')
            if (key !in swept) {
                // A session kept across the process ending (its folder holds the mark) is its owner's to end.
                fileSystem.listFilesOrNothing(root).filter(isSession)
                    .filterNot { name -> fileSystem.exists("${root.trimEnd('/')}/$name/$KEPT_SESSION_MARK") }
                    .forEach { name ->
                    fileSystem.deleteRecursively("${root.trimEnd('/')}/$name").onFailure {
                        Logger.w(tag, "Could not remove an abandoned session $name: ${it.message}")
                    }
                }
                swept.add(key)
            }
        }
        return makeSession()
    }

    companion object {
        /** The mark of a session kept across the process ending: the sweep of earlier processes leaves its folder. */
        const val KEPT_SESSION_MARK = ".kept"

        /** The video edit's sessions (`device-video-<time>-<random>`). */
        val videoEdits = AbandonedSessions("VideoEditSource") { it.matches(Regex("device-video-[0-9]+-[0-9a-z]+")) }

        /** The photo export's sessions (`photo_export/<uuid>`): this process's, and a new process's for a test. */
        val photoExports = photoExportSessions()
        fun photoExportSessions() =
            AbandonedSessions("PhotoExport") { it.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) }
    }
}
