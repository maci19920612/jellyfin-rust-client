package dev.jellyfinrust.client.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ServerUrlTest {
    @Test
    fun addsSchemeWhenMissing() = assertEquals("http://192.168.1.5:8096", normalizeServerUrl("192.168.1.5:8096"))

    @Test
    fun dropsTrailingSlash() = assertEquals("http://h:8096", normalizeServerUrl("http://h:8096/"))

    @Test
    fun dropsWebSuffix() = assertEquals("http://h:8096", normalizeServerUrl("http://h:8096/web"))

    @Test
    fun dropsWebPageAndFragment() =
        assertEquals("https://h/jf", normalizeServerUrl("https://h/jf/web/index.html#!/home.html"))

    @Test
    fun keepsHttpsAndPathPrefix() = assertEquals("https://media.example/jellyfin", normalizeServerUrl("https://media.example/jellyfin/"))

    @Test
    fun trimsSpaces() = assertEquals("http://h:8096", normalizeServerUrl("  http://h:8096  "))

    @Test
    fun blankThrows() {
        val e = assertFailsWith<IllegalArgumentException> { normalizeServerUrl("   ") }
        assertEquals("Enter a server address", e.message)
    }
}
