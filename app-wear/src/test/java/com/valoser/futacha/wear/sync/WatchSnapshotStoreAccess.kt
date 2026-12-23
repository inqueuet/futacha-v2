package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WatchSnapshot
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * What the watch's store holds in this process (what it shows, the counts it remembers, the files held unwritten), read
 * and set by reflection: only its publish functions write those in the app (WatchSnapshotPublishArchitectureTest), and a
 * test that plays a new process, or looks at one and comes back, sets them directly.
 */
internal object WatchSnapshotStoreAccess {
    private fun field(name: String) = WatchSnapshotStore::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private val shown get() = field("snapshotState").get(WatchSnapshotStore) as MutableStateFlow<WatchSnapshot?>

    @Suppress("UNCHECKED_CAST")
    private val unwritten get() = field("unwritten").get(WatchSnapshotStore) as MutableSet<String>

    class Held(val shown: WatchSnapshot?, val baselines: Any?, val unwritten: Set<String>)

    /** As a new process: nothing shown, nothing remembered, no file held unwritten. */
    fun forget() = restore(Held(null, null, emptySet()))

    fun held() = Held(shown.value, field("newReplyBaselines").get(WatchSnapshotStore), unwritten.toSet())

    fun restore(held: Held) {
        // The order of the read-aloud updates is read again from its file, as by a new process.
        field("readAloudOrdering").set(WatchSnapshotStore, null)
        // The cutoff of the phone's lock likewise (it is kept on disk).
        WatchTitlesHiddenUpTo.forgetForTest()
        shown.value = held.shown
        field("newReplyBaselines").set(WatchSnapshotStore, held.baselines)
        unwritten.clear()
        unwritten.addAll(held.unwritten)
    }
}
