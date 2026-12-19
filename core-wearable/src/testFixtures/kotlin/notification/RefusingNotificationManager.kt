package com.valoser.futacha.shared.notification

import android.app.Notification
import android.app.NotificationManager
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNotificationManager

/**
 * The system's NotificationManager refusing every post while [refusing] (as Android does without the permission, or
 * with a SecurityException from a vendor build): a caller's own test makes the refusal happen where the caller really
 * posts, not only in the part's test. Use with `@Config(shadows = [RefusingNotificationManager::class])`; it is off at
 * the start of each test ([reset]).
 */
@Implements(NotificationManager::class)
class RefusingNotificationManager : ShadowNotificationManager() {
    @Implementation
    override fun notify(id: Int, notification: Notification) {
        refuseOr { super.notify(id, notification) }
    }

    @Implementation
    override fun notify(tag: String?, id: Int, notification: Notification) {
        refuseOr { super.notify(tag, id, notification) }
    }

    private inline fun refuseOr(post: () -> Unit) {
        if (refusing) {
            refused++
            throw SecurityException("refused by the system")
        }
        post()
    }

    companion object {
        @Volatile var refusing = false
        /** How many posts were refused: a test that refused none tried nothing. */
        @Volatile var refused = 0

        fun reset() {
            refusing = false
            refused = 0
        }
    }
}
