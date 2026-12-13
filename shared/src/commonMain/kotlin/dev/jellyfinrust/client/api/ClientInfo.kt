package dev.jellyfinrust.client.api

import dev.jellyfinrust.client.AppInfo
import io.ktor.http.encodeURLParameter

/** Who is calling: sent with every request so the server can list this device's session. */
data class ClientInfo(
    val deviceName: String,
    val deviceId: String,
    val clientName: String = AppInfo.NAME,
    val version: String = AppInfo.VERSION,
)

/** Where to send authenticated calls and as whom. */
data class Credentials(val baseUrl: String, val userId: String, val token: String)

/**
 * The `Authorization` header Jellyfin expects. Upstream Jellyfin URL-decodes each value and has no
 * backslash escapes, so `"`, `\`, `%` and `+` are percent-encoded, as is non-ASCII text (header
 * values must be ASCII). Everything else, commas included (both servers read them inside quotes),
 * stays as typed. ../rust-impl doesn't decode, so it shows only those rare characters encoded.
 */
fun authorizationHeader(info: ClientInfo, token: String?): String = buildString {
    append("MediaBrowser ")
    append("Client=\"").append(headerValue(info.clientName)).append("\", ")
    append("Device=\"").append(headerValue(info.deviceName)).append("\", ")
    append("DeviceId=\"").append(headerValue(info.deviceId)).append("\", ")
    append("Version=\"").append(headerValue(info.version)).append('"')
    if (token != null) append(", Token=\"").append(headerValue(token)).append('"')
}

private fun headerValue(value: String): String = buildString {
    val nonAscii = StringBuilder()
    fun flush() {
        if (nonAscii.isNotEmpty()) append(nonAscii.toString().encodeURLParameter())
        nonAscii.clear()
    }
    for (ch in value) {
        if (ch.code in 0x20..0x7E) {
            flush()
            if (ch in SPECIAL) append('%').append(ch.code.toString(16).uppercase().padStart(2, '0')) else append(ch)
        } else {
            nonAscii.append(ch)
        }
    }
    flush()
}

/** Characters that end a quoted value or that a URL-decoding server would change. */
private const val SPECIAL = "\"\\%+"
