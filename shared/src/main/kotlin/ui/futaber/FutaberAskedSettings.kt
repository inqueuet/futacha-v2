package com.valoser.futacha.shared.ui.futaber

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The settings a post goes out with, as the person last asked for them: the stored value comes back only after its write,
 * and a post sent in between went out with the name, the mail, the confirmation or the delete key from before.
 *
 * [ask] is called as the person acts and counts at once; [settle] ends it once the stored value is seen, or a while after
 * the write (another writer may have changed it since). [Asked.end] must run however the write ends: after a failure the
 * stored value is what counts again. A newer ask of the same setting takes the place of the one before, whose end then
 * changes nothing.
 */
internal class FutaberAskedSettings {
    internal inner class Asked(val key: String, val value: String) {
        fun end() {
            if (current[key] === this) current.remove(key)
        }
    }

    private val current = mutableStateMapOf<String, Asked>()

    fun ask(key: String, value: String): Asked = Asked(key, value).also { current[key] = it }

    /** The value [key] has for the person: the one asked for, else [stored]. */
    fun value(key: String, stored: String?): String? = current[key]?.value ?: stored

    /** Waits, its write done, until [stored] shows [asked]'s value, at most [FUTABER_ASKED_SHOWN_WAIT_MS]. */
    suspend fun settle(asked: Asked, stored: () -> String?) {
        val _ = withTimeoutOrNull(FUTABER_ASKED_SHOWN_WAIT_MS) { snapshotFlow(stored).first { it == asked.value } }
    }
}

internal const val FUTABER_ASKED_SHOWN_WAIT_MS = 5_000L

/** The delete key among the asked settings: it is kept in the app's store, not in this mode's rows. */
internal const val FUTABER_ASKED_DELETE_KEY = "deleteKey"

/** This mode's rows a post is sent with. */
internal val FUTABER_POST_SETTING_KEYS: Set<String> = setOf(
    FutaberPreferenceKeys.POST_NAME, FutaberPreferenceKeys.POST_EMAIL,
    FutaberPreferenceKeys.POST_CONFIRM, FutaberPreferenceKeys.POST_IMAGE_QUALITY
)
