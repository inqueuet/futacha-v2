package com.valoser.futacha.shared.audio

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture

/**
 * 9-4: the player behind the read-aloud media session. It plays nothing itself (the TTS engine and VOICEVOX's
 * AudioTrack do, as before); it shows the reading to the system and passes the system's buttons on.
 *
 * - [active] is true while the service protects a reading (a lease is held). Otherwise the player is idle and empty.
 * - With a reader registered in [ReadAloudMediaControl], play / pause / stop / next / previous go to that reader and
 *   the item shows its thread title, board and position ("12／80"). One item for the whole thread, not one per post.
 *   While the app lock is set ([com.valoser.futacha.shared.service.TitlesOutsideTheApp]) the title and board stay
 *   out: the item is "読み上げ" with the position.
 * - Without one, the item is "読み上げ" and only pause and stop are offered, both of which end the reading through
 *   [onStopWithoutReader] (what the session did before 9-4).
 *
 * No seek bar: the length is unknown and seeking inside an item is not offered.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ReadAloudPlayer(
    looper: Looper,
    private val onStopWithoutReader: () -> Unit
) : SimpleBasePlayer(looper) {
    private val handler = Handler(looper)
    private var active = false
    /** A play/pause the reader has not reported yet; the player shows the request until then (audit 1). */
    private var pendingPlayWhenReady: Pair<Boolean, SettableFuture<Unit>>? = null
    /** Replaced requests whose futures are posted to complete; [handleRelease] completes them itself. */
    private val queuedCompletions = mutableListOf<SettableFuture<Unit>>()
    internal val queuedCompletionCountForTest: Int get() = queuedCompletions.size
    private val removeListener = ReadAloudMediaControl.addListener {
        post {
            completePendingPlayWhenReady(onlyIfReached = true)
            invalidateState()
        }
    }

    /** The title and board leave the controls while the app lock is set, and come back when it is taken off. */
    private val removeTitlesListener = com.valoser.futacha.shared.service.TitlesOutsideTheApp.addListener { post { invalidateState() } }

    private fun completePendingPlayWhenReady(onlyIfReached: Boolean) {
        val (target, future) = pendingPlayWhenReady ?: return
        val reader = ReadAloudMediaControl.current()
        if (onlyIfReached && reader != null && reader.isPlaying != target) return
        pendingPlayWhenReady = null
        future.set(Unit)
    }

    private fun post(block: () -> Unit) {
        if (Looper.myLooper() == handler.looper) block() else handler.post(block)
    }

    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        invalidateState()
    }

    override fun getState(): State {
        val reader = ReadAloudMediaControl.current()
        val commands = Player.Commands.Builder()
            .addAll(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP, Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_RELEASE)
            .apply { if (reader != null) addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS) }
            .build()
        val builder = State.Builder().setAvailableCommands(commands)
        if (!active) {
            return builder.setPlaybackState(Player.STATE_IDLE)
                .setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST).build()
        }
        // With the app lock set, the lock screen, the shade, Bluetooth and a car show "読み上げ" and the position only.
        val titlesHidden = com.valoser.futacha.shared.service.TitlesOutsideTheApp.hidden.value
        val title = reader?.title?.takeUnless { titlesHidden } ?: DEFAULT_TITLE
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setDisplayTitle(title)
            .setArtist(reader?.boardName?.takeUnless { titlesHidden })
            .setSubtitle(reader?.positionText)
            .build()
        val item = MediaItemData.Builder(ITEM_UID)
            .setMediaItem(MediaItem.Builder().setMediaId(ITEM_UID).setMediaMetadata(metadata).build())
            .setMediaMetadata(metadata)
            .setDurationUs(C.TIME_UNSET)
            .setIsSeekable(false)
            .build()
        return builder.setPlaylist(listOf(item))
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(reader?.isPlaying ?: true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        val command = if (playWhenReady) ReadAloudMediaControl.Command.Play else ReadAloudMediaControl.Command.Pause
        // The older request's future is completed only after this one is returned (audit 2): completing it
        // first could leave no operation pending for a moment, and the player would show the reader's old state.
        val previous = pendingPlayWhenReady
        pendingPlayWhenReady = null
        try {
            if (!ReadAloudMediaControl.dispatch(command)) {
                if (!playWhenReady) onStopWithoutReader()
                return Futures.immediateVoidFuture()
            }
            if (ReadAloudMediaControl.current()?.isPlaying == playWhenReady) return Futures.immediateVoidFuture()
            // The reader answers asynchronously: keep showing the request until it does, so the button
            // does not flip back for a moment; give up after a while if it never does.
            val future = SettableFuture.create<Unit>()
            pendingPlayWhenReady = playWhenReady to future
            handler.postDelayed({
                if (pendingPlayWhenReady?.second === future) completePendingPlayWhenReady(onlyIfReached = false)
            }, PLAY_WHEN_READY_TIMEOUT_MILLIS)
            return future
        } finally {
            previous?.second?.let { future ->
                queuedCompletions += future
                handler.post { if (queuedCompletions.remove(future)) future.set(Unit) }
            }
        }
    }

    override fun handleStop(): ListenableFuture<*> {
        ReadAloudMediaControl.dispatch(ReadAloudMediaControl.Command.Stop)
        onStopWithoutReader()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ->
                ReadAloudMediaControl.dispatch(ReadAloudMediaControl.Command.Next)
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
                ReadAloudMediaControl.dispatch(ReadAloudMediaControl.Command.Previous)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        removeListener()
        removeTitlesListener()
        handler.removeCallbacksAndMessages(null)
        // The posts that would have completed older requests are gone with the callbacks (audit 3).
        queuedCompletions.toList().also { queuedCompletions.clear() }.forEach { it.set(Unit) }
        completePendingPlayWhenReady(onlyIfReached = false)
        return Futures.immediateVoidFuture()
    }

    companion object {
        internal const val DEFAULT_TITLE = "読み上げ"
        private const val ITEM_UID = "futacha-read-aloud"
        private const val PLAY_WHEN_READY_TIMEOUT_MILLIS = 2_000L
    }
}
