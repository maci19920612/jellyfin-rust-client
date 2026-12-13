package dev.jellyfinrust.client.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClientInfoTest {
    private val info = ClientInfo(deviceName = "Mac", deviceId = "abc")

    @Test
    fun headerWithoutToken() {
        assertEquals(
            "MediaBrowser Client=\"Jellyfin Rust\", Device=\"Mac\", DeviceId=\"abc\", Version=\"1.0.0\"",
            authorizationHeader(info, token = null),
        )
    }

    @Test
    fun headerWithToken() {
        assertTrue(authorizationHeader(info, token = "t1").endsWith(", Token=\"t1\""))
    }

    @Test
    fun headerEscapesQuotesAndBackslashes() {
        val header = authorizationHeader(ClientInfo(deviceName = "My \"Mac\" \\ 1", deviceId = "abc"), null)
        assertTrue("Device=\"My \\\"Mac\\\" \\\\ 1\"" in header, header)
    }

    @Test
    fun headerPercentEncodesOnlyNonAscii() {
        // HTTP header values must be ASCII; plain ASCII stays readable on servers that don't decode.
        val header = authorizationHeader(ClientInfo(deviceName = "Dávid's PC", deviceId = "abc"), null)
        assertTrue("Device=\"D%C3%A1vid's PC\"" in header, header)
    }
}
