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
 * The `Authorization` header Jellyfin expects. Quotes and backslashes are escaped, which both
 * upstream Jellyfin and ../rust-impl parse. Only non-ASCII text is percent-encoded, because header
 * values must be ASCII; plain names stay readable on servers that don't decode.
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
            if (ch == '"' || ch == '\\') append('\\')
            append(ch)
        } else {
            nonAscii.append(ch)
        }
    }
    flush()
}
