package com.valoser.futacha.shared.network.aimoge


internal const val AIMOGE_REQUEST_TIMEOUT_MS = 30_000L
internal const val AIMOGE_CONNECT_TIMEOUT_MS = 15_000L
internal const val AIMOGE_SOCKET_TIMEOUT_MS = 30_000L

/** Set once by the Application, so the clients made by screens (given no version) also send it. */
object AimogeAppVersion {
    @Volatile
    var value: String = ""
}

/** The app's own name and version, never a browser's. */
fun aimogeUserAgent(appVersion: String): String =
    "futacha/${appVersion.ifBlank { AimogeAppVersion.value }.ifBlank { "unknown" }}"
