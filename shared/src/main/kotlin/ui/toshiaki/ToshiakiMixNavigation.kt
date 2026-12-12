package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicEvent

/** Only an explicit MIX row opening may create a MAIN thread with a MIX return. */
internal fun toshiakiMixIdAfterNavigation(id: String?, event: ClassicEvent, keepMixReturn: Boolean = false): String? =
    when (event) {
        is ClassicEvent.OpenCatalog -> null
        is ClassicEvent.OpenHost -> if (event.host == ClassicHost.Main) null else id
        is ClassicEvent.OpenThread -> if (keepMixReturn) id else null
        else -> id
    }
