package com.valoser.futacha.shared.util

import android.os.Build

/**
 * Up to Android 10 the keyboard takes a physical BACK before Compose sees it, and does not always tell that it went. A
 * range, not the versions it was seen on: 8.1 and 9, between the two once named here, needed one BACK more to close the
 * search (AndroidVersionRangeArchitectureTest).
 */
fun isLegacyCompatImeBackBehavior(): Boolean =
    Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q
