package com.valoser.futacha.shared.repo.mock

/**
 * Benchmark builds only. The app's BenchmarkFixtureReceiver (disabled in shipping builds) sets this so
 * the tutorial thread can be measured as a large thread. 0 keeps the normal checked-in thread.
 */
object BenchmarkFixtureHooks {
    const val MAX_THREAD_POSTS = 2_000

    @Volatile
    var largeThreadPostCount: Int = 0
        set(value) {
            field = value.coerceIn(0, MAX_THREAD_POSTS)
        }

    /** The thread number of the second catalog thread; the thread itself is a copy of the tutorial thread. */
    const val SECOND_THREAD_ID = "1364612021"
    const val SECOND_THREAD_TITLE = "二つ目のスレ"

    /**
     * True puts a second thread in the tutorial catalog, so a test can open two threads (two tabs) with nothing
     * leaving the device (Phase 12, 12-3 (a)). False keeps the normal one-thread catalog.
     */
    @Volatile
    var secondTutorialThread: Boolean = false
}
