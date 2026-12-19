package com.valoser.futacha.shared.media.video

import com.valoser.futacha.shared.media.video.model.MosaicDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** One immutable edit preview. Native preparation/player holds keep its source alive on close. */
internal class VideoEditPlayback(
    val info: VideoEditInfo,
    val document: MosaicDocument,
    val startUs: Long,
    private val onPosition: (Long) -> Unit,
    private val onEnded: () -> Unit
) : AutoCloseable {
    private data class Lifetime(val active: Boolean = true, val readers: Int = 0)
    private val lifetime = MutableStateFlow(Lifetime())
    val isActive get() = lifetime.value.active
    var pausePlayer: (() -> Unit)? = null
    // The last frame the player told; the stop answers it.
    @kotlin.concurrent.Volatile private var lastUs: Long = startUs

    /**
     * Stops the preview where the player is, and answers that frame: the player is paused first, which tells its last
     * position (it may have gone on since the last poll), and only then is the preview ended. Copying the position
     * before the pause went back to the frame of the last poll.
     */
    fun stop(): Long {
        if (isActive) pausePlayer?.invoke()
        close()
        return lastUs
    }

    fun retain(): AutoCloseable {
        lifetime.update {
            if (!it.active) throw CancellationException("編集プレビューは終了しました")
            it.copy(readers = it.readers + 1)
        }
        val released = MutableStateFlow(false)
        return AutoCloseable {
            if (released.compareAndSet(false, true)) lifetime.update { it.copy(readers = it.readers - 1) }
        }
    }

    fun position(timeUs: Long) {
        if (!isActive) return
        val at = info.frames.atOrBefore(timeUs.coerceIn(0, info.frames.durationUs))
        lastUs = at
        onPosition(at)
    }
    fun ended() { if (isActive) { position(info.frames.timeAt(info.frames.size - 1)); onEnded() } }
    override fun close() { lifetime.update { it.copy(active = false) } }
    suspend fun awaitReleased() { lifetime.first { !it.active && it.readers == 0 } }
}
