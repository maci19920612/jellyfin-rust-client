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
 * The `Authorization` header Jellyfin expects. Values are percent-encoded, as upstream clients do,
 * so quotes and non-ASCII device names can't break the header.
 */
fun authorizationHeader(info: ClientInfo, token: String?): String = buildString {
    append("MediaBrowser ")
    append("Client=\"").append(info.clientName.encodeURLParameter()).append("\", ")
    append("Device=\"").append(info.deviceName.encodeURLParameter()).append("\", ")
    append("DeviceId=\"").append(info.deviceId.encodeURLParameter()).append("\", ")
    append("Version=\"").append(info.version.encodeURLParameter()).append('"')
    if (token != null) append(", Token=\"").append(token.encodeURLParameter()).append('"')
}
