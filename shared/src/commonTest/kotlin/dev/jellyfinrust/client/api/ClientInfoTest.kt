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
    fun headerVersionHasNoCommitHash() {
        val header = authorizationHeader(info, token = null)
        assertTrue("Version=\"1.0.0\"" in header, header)
        assertTrue("(" !in header && "-dirty" !in header, header)
    }

    @Test
    fun headerWithToken() {
        assertTrue(authorizationHeader(info, token = "t1").endsWith(", Token=\"t1\""))
    }

    @Test
    fun headerPercentEncodesWhatServersReadSpecially() {
        // Upstream Jellyfin URL-decodes values and has no backslash escapes; a raw quote would end the value.
        val header = authorizationHeader(ClientInfo(deviceName = "Bob's \"Work\" Mac \\ 1+2 100%", deviceId = "abc"), null)
        assertTrue("Device=\"Bob's %22Work%22 Mac %5C 1%2B2 100%25\"" in header, header)
    }

    @Test
    fun commasStayReadable() {
        // Both upstream Jellyfin and ../rust-impl read commas inside a quoted value.
        val header = authorizationHeader(ClientInfo(deviceName = "Living Room, 4K", deviceId = "abc"), null)
        assertTrue("Device=\"Living Room, 4K\"" in header, header)
    }

    @Test
    fun headerPercentEncodesOnlyNonAscii() {
        // HTTP header values must be ASCII; plain ASCII stays readable on servers that don't decode.
        val header = authorizationHeader(ClientInfo(deviceName = "Dávid's PC", deviceId = "abc"), null)
        assertTrue("Device=\"D%C3%A1vid's PC\"" in header, header)
    }
}
