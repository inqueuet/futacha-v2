package com.valoser.futacha.shared.mode

/** Volume-key actions are dispatched by the Android host to the active compat screen. */
enum class ModeVolumeKey {
    UP,
    DOWN
}

/**
 * The original reference app handled volume keys at Activity level.  Keep the host hook
 * tiny and platform-neutral so the Compose screens can own the actual scroll
 * behavior without leaking Android KeyEvent into commonMain.
 *
 * Phase 14 11-D8: one per Activity ([ModeInputHost]), no longer one per process; screens reach theirs with
 * [volumeKeyBus].
 */
class VolumeKeyBus {
    private var owner: Any? = null
    private var handler: ((ModeVolumeKey) -> Boolean)? = null

    fun register(owner: Any, handler: (ModeVolumeKey) -> Boolean) {
        this.owner = owner
        this.handler = handler
    }

    fun unregister(owner: Any) {
        if (this.owner === owner) {
            this.owner = null
            this.handler = null
        }
    }

    fun dispatch(key: ModeVolumeKey): Boolean = handler?.invoke(key) == true
}
