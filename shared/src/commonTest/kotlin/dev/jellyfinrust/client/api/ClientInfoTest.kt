package dev.jellyfinrust.client.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClientInfoTest {
    private val info = ClientInfo(deviceName = "Mac", deviceId = "abc")

    @Test
    fun headerWithoutToken() {
        assertEquals(
            "MediaBrowser Client=\"Jellyfin%20Rust\", Device=\"Mac\", DeviceId=\"abc\", Version=\"1.0.0\"",
            authorizationHeader(info, token = null),
        )
    }

    @Test
    fun headerWithToken() {
        assertTrue(authorizationHeader(info, token = "t1").endsWith(", Token=\"t1\""))
    }

    @Test
    fun headerEncodesQuotesAndNonAscii() {
        val header = authorizationHeader(ClientInfo(deviceName = "Dávid \"M\"", deviceId = "abc"), null)
        assertTrue("Device=\"D%C3%A1vid%20%22M%22\"" in header, header)
    }
}
