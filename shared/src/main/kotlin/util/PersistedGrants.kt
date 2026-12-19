package com.valoser.futacha.shared.util

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The system's list of persisted grants, as [PersistedGrants] asks it. Each call may throw (a refused or a lost binder). */
internal interface GrantSystem {
    /**
     * The bits ([android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION], [android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION])
     * a persisted grant of [uri] gives now; 0 when none. Each bit on its own: a grant held for reading only is not "none".
     */
    fun heldFlags(uri: String): Int
    fun take(uri: String, flags: Int)
    fun release(uri: String, flags: Int)
}

/** The system's own list, through the app's [ContentResolver]: the only code that takes, lists or releases a grant. */
internal class AndroidGrantSystem(private val resolver: ContentResolver) : GrantSystem {
    override fun heldFlags(uri: String): Int = resolver.persistedUriPermissions.filter { it.uri.toString() == uri }.fold(0) { bits, grant ->
        bits or (if (grant.isReadPermission) android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
            (if (grant.isWritePermission) android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
    }

    override fun take(uri: String, flags: Int) = resolver.takePersistableUriPermission(Uri.parse(uri), flags)

    override fun release(uri: String, flags: Int) = resolver.releasePersistableUriPermission(Uri.parse(uri), flags)
}

/** What [PersistedGrants.withGrant] gives its block: the grant is in hand until the block ends. */
internal class GrantInHand internal constructor(
    /**
     * The bits this holding added to what was persisted before any holder came: the only ones it may give back, now or
     * (written in a record) after a restart. 0 when every bit was held before.
     */
    val addedFlags: Int,
) {
    @Volatile internal var kept = false
        private set

    /** The grant stays after the block (a setting now names it). Once kept, no later end of any holder releases its bits. */
    fun keep() {
        kept = true
    }
}

/** How a [PersistedGrants.withGrant] ended. */
internal sealed interface GrantHold<out T> {
    data class Ran<T>(val value: T) : GrantHold<T>

    /** The grant could not be had (the list did not read, or the take was refused); the block never ran. */
    data class NotTaken(val error: Throwable) : GrantHold<Nothing>
}

/**
 * The one owner of the app's persisted grants. A grant is taken for a block and given back after it unless the block kept
 * it, or it was held before any holder came (another mode, drawing or the backup settings use it), or another holder still
 * has it in hand. Two picks of one folder used to decide "held before" each on their own: the second saw the first one's
 * fresh grant as held before and took the folder, and the first one's clean-up then released it under the second.
 *
 * Each bit (read, write) is its own: only the bits no holder found held are given back, and only once no holder of the
 * address is left, whatever bits each asked for. A folder held for reading only (by another mode) and picked for writing
 * too lost its reading when the pick was not taken, as "held before" was asked of both bits at once.
 *
 * Taking a grant and counting its holder are one step a cancel does not split (the take ran on the IO thread, and a
 * cancel as it came back left it taken and uncounted, never given back); a cancel after that step, before the block
 * runs, gives it back as any other end does.
 *
 * The holders of one grant are counted here (memory only: a killed process leaves a taken grant persisted, which is the
 * safe side, and the next pick reads the system's list again). Only the system's grant calls of one address are put in order
 * (a [KeyedMutex]); no disk, database or other app is waited on there. Every grant call runs on [AppDispatchers.io], never on
 * the caller's thread, and a call that throws is an answer, not a crash: the list not reading is [GrantHold.NotTaken].
 */
internal class PersistedGrants {
    /** One address's holders, whatever bits each asked for: the system keeps one grant per address. */
    private class Holders {
        var count = 0

        /** The bits some holder asked for, and of those the ones the system held before the first holder asked for them. */
        var covered = 0
        var heldBefore = 0

        /** The bits a holder kept (a setting names them): never given back by a later end. */
        var kept = 0
    }

    private val order = KeyedMutex<String>()
    private val holders = HashMap<String, Holders>()

    suspend fun <T> withGrant(system: GrantSystem, uri: String, flags: Int, block: suspend (GrantInHand) -> T): GrantHold<T> {
        // Not cancellable: the take and the count are one step, so a cancel cannot leave a grant taken and uncounted.
        val entered = withContext(NonCancellable) { runSuspendCatchingPreservingCancellation { enter(system, uri, flags) } }
        val added = entered.getOrElse { return GrantHold.NotTaken(it) }
        val hand = GrantInHand(added)
        try {
            // A caller cancelled while it was taken gives it back here, in the finally below.
            currentCoroutineContext().ensureActive()
            return GrantHold.Ran(block(hand))
        } finally {
            // Also after a failure or a cancel of the block: given back once, on a thread of its own.
            withContext(NonCancellable) { leave(system, uri, flags, hand.kept) }
        }
    }

    /** For the tests: the grants some holder has in hand now. */
    internal fun inHand(): Set<String> = synchronized(holders) { holders.keys.toSet() }

    /**
     * A grant a save left when the process did not live to finish it, given back at the next start; not while a holder
     * of this process has it in hand (a pick of the same document may already have begun).
     */
    suspend fun releaseLeftover(system: GrantSystem, uri: String, flags: Int) {
        if (flags == 0) return // nothing was added by the save: every bit was held before it
        order.withLock(uri) {
            if (synchronized(holders) { uri in holders }) return@withLock
            withContext(AppDispatchers.io) {
                val _ = runCatching { system.release(uri, flags) }
            }
        }
    }

    /**
     * Counts a holder, taking the grant; the bits it added to what was held before any holder came. A bit another holder
     * of this process took is not "held before" (it goes back when the last holder leaves); the system's list is asked
     * only about bits no holder asked for yet.
     */
    private suspend fun enter(system: GrantSystem, uri: String, flags: Int): Int = order.withLock(uri) {
        val entry = synchronized(holders) { holders[uri] }
        val asked = flags and (entry?.covered ?: 0).inv()
        val (heldBefore, taken) = withContext(AppDispatchers.io) {
            val before = if (asked == 0) 0 else system.heldFlags(uri) and asked
            // Taken again even when held: the system keeps it once, and a grant the list showed for read only is widened.
            before to runCatching { system.take(uri, flags) }
        }
        taken.getOrThrow()
        synchronized(holders) {
            val now = holders.getOrPut(uri) { Holders() }
            now.count += 1
            now.covered = now.covered or asked
            now.heldBefore = now.heldBefore or heldBefore
            flags and now.heldBefore.inv()
        }
    }

    private suspend fun leave(system: GrantSystem, uri: String, flags: Int, kept: Boolean) = order.withLock(uri) {
        val release: Int = synchronized(holders) {
            val entry = holders.getValue(uri)
            entry.count -= 1
            if (kept) entry.kept = entry.kept or flags
            if (entry.count > 0) return@synchronized 0
            holders.remove(uri)
            entry.covered and entry.heldBefore.inv() and entry.kept.inv()
        }
        if (release != 0) {
            withContext(AppDispatchers.io) {
                try {
                    system.release(uri, release) // only the bits no holder found held, and none kept
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
                    // Left persisted: the safe side (a grant too many, never a folder that stopped working).
                    Logger.w("PersistedGrants", "A grant could not be given back: ${failure.message}")
                }
            }
        }
    }
}

/** The app's one [PersistedGrants]: grants are app-wide, as long-lived as the process. */
internal val appGrants = PersistedGrants()
