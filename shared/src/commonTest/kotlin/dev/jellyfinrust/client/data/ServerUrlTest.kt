package dev.jellyfinrust.client.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerUrlTest {
    @Test
    fun addsSchemeWhenMissing() = assertEquals("http://192.168.1.5:8096", normalizeServerUrl("192.168.1.5:8096"))

    @Test
    fun dropsTrailingSlash() = assertEquals("http://h:8096", normalizeServerUrl("http://h:8096/"))

    @Test
    fun keepsAPathThatOnlyPassesThroughAWebFolder() {
        assertEquals("http://h/web/jellyfin", normalizeServerUrl("http://h/web/jellyfin"))
        assertEquals("http://h/web/jellyfin", normalizeServerUrl("http://h/web/jellyfin/web/"))
        assertEquals("http://h/website", normalizeServerUrl("http://h/website"))
    }

    @Test
    fun dropsTheWebUiPageEvenWithExtraTrailingSlashes() {
        assertEquals("http://h:8096", normalizeServerUrl("http://h:8096/web//"))
        assertEquals("http://h:8096", normalizeServerUrl("http://h:8096/web/index.html/"))
    }

    @Test
    fun webUiFallbackCutsAtTheLastWebFolder() {
        assertEquals("http://h", webUiFallback("http://h/web/configurationpage"))
        assertEquals("http://h/jf", webUiFallback("http://h/jf/web/a/b"))
        assertEquals("http://h/web/x", webUiFallback("http://h/web/x/web/home"))
        assertEquals(null, webUiFallback("http://h/jf"))
        assertEquals(null, webUiFallback("http://h/website/x"))
        assertEquals(null, webUiFallback("http://h"))
    }

    @Test
    fun dropsTheWebUiPageAtTheEnd() {
        assertEquals("http://h/jf", normalizeServerUrl("http://h/jf/web/"))
        assertEquals("http://h/jf", normalizeServerUrl("http://h/jf/WEB/home.html"))
    }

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
    fun schemeInQueryDoesNotCount() =
        assertEquals("http://192.168.1.10:8096", normalizeServerUrl("192.168.1.10:8096/web/index.html?redirect=http://x"))

    @Test
    fun schemeAndHostAreLowercased() =
        assertEquals("https://media.example.com:8920/Jellyfin", normalizeServerUrl("HTTPS://Media.Example.COM:8920/Jellyfin"))

    @Test
    fun credentialsInTheAddressAreRejected() {
        val error = assertFailsWith<IllegalArgumentException> { normalizeServerUrl("https://me:secret@jf.example.com") }
        assertEquals("Remove the user name and password from the address", error.message)
    }

    @Test
    fun anAddressWithoutAHostIsRejected() {
        assertEquals("Enter a server address", assertFailsWith<IllegalArgumentException> { normalizeServerUrl("http:///jf") }.message)
        assertFailsWith<IllegalArgumentException> { normalizeServerUrl("me@") }
    }

    @Test
    fun blankThrows() {
        val e = assertFailsWith<IllegalArgumentException> { normalizeServerUrl("   ") }
        assertEquals("Enter a server address", e.message)
    }

    @Test
    fun plainHttpToInternetHostIsInsecure() {
        assertTrue(sendsPasswordInClear("http://media.example.com:8096"))
        assertTrue(sendsPasswordInClear("example.com"))
        assertTrue(sendsPasswordInClear("http://8.8.8.8"))
        assertTrue(sendsPasswordInClear("http://bob@media.example.com"))
        assertTrue(sendsPasswordInClear("http://bob:pw@media.example.com:8096"))
        assertTrue(sendsPasswordInClear("http://[::ffff:8.8.8.8]"))
        assertTrue(sendsPasswordInClear("http://[2001:db8::1]"))
    }

    @Test
    fun localOrHttpsIsNotFlagged() {
        for (ok in listOf(
            "https://media.example.com", "192.168.1.5:8096", "http://10.0.0.2", "http://172.20.1.1",
            "http://127.0.0.1:8150", "http://localhost:8096", "http://nas.local", "http://nas",
            "http://[::1]:8096", "http://[fd00::5]", "http://[febf::1]", "http://[::ffff:192.168.1.2]",
            "http://100.101.102.103", "", "  ",
        )) {
            assertFalse(sendsPasswordInClear(ok), ok)
        }
    }

    @Test
    fun dotlessNumericAddressesAreJudgedAsIpv4() {
        assertTrue(sendsPasswordInClear("http://134744072:8096")) // 8.8.8.8
        assertTrue(sendsPasswordInClear("http://0x08080808")) // 8.8.8.8 in hex
        assertFalse(sendsPasswordInClear("http://3232235777")) // 192.168.1.1
        assertTrue(sendsPasswordInClear("http://99999999999")) // not an address at all: warn
        assertFalse(sendsPasswordInClear("http://nas:8096"))
    }

    @Test
    fun zeroPaddedOctetsAreNotTrusted() {
        assertTrue(sendsPasswordInClear("http://010.0.0.1:8096")) // octal to some resolvers: 8.0.0.1
        assertFalse(sendsPasswordInClear("http://10.0.0.1:8096"))
        assertFalse(sendsPasswordInClear("http://192.168.0.10"))
        assertTrue(sendsPasswordInClear("http://0167772161")) // 10.0.0.1 in decimal, 1.212.0.113 in octal
    }

    @Test
    fun underServerIgnoresDefaultPortAndHostCase() {
        assertTrue(isUnderServer("https://media.example.com/Items/1/Images/Primary", "https://Media.Example.com:443"))
        assertTrue(isUnderServer("http://h:8096/jf/Items/1", "http://h:8096/jf"))
    }

    @Test
    fun underServerRejectsOtherPlaces() {
        assertFalse(isUnderServer("http://other/Items/1", "http://h"))
        assertFalse(isUnderServer("http://h:8097/Items/1", "http://h:8096"))
        assertFalse(isUnderServer("http://h/jfx/Items/1", "http://h/jf"))
        assertFalse(isUnderServer("https://h/Items/1", "http://h"))
        assertFalse(isUnderServer("https://host/jellyfin/../other-app/x.jpg", "https://host/jellyfin"))
        assertFalse(isUnderServer("https://host/jellyfin/%2e%2e/other-app/x.jpg", "https://host/jellyfin"))
        assertFalse(isUnderServer("https://host/jellyfin/%2E./other-app/x.jpg", "https://host/jellyfin"))
        assertFalse(isUnderServer("https://host/jellyfin/..%2fother-app/x.jpg", "https://host/jellyfin"))
        assertFalse(isUnderServer("https://host/jellyfin/..%5Cother-app/x.jpg", "https://host/jellyfin"))
        assertFalse(isUnderServer("https://host/jellyfin/..;/other-app/x.jpg", "https://host/jellyfin"))
        assertFalse(isUnderServer("https://host/jellyfin/..%3Bx/other-app/x.jpg", "https://host/jellyfin"))
    }

    @Test
    fun aLinkLocalAddressWithAZoneIsNotTheInternet() {
        assertFalse(sendsPasswordInClear("http://[fe80::1%25en0]:8096"))
        assertFalse(sendsPasswordInClear("http://[fe80::1%en0]:8096"))
        assertTrue(sendsPasswordInClear("http://[2001:db8::1%25en0]:8096"))
    }

    @Test
    fun localNetworkHostMatchesPrivateLinkLocalMdnsAndSingleLabel() {
        for (local in listOf(
            // RFC1918 IPv4 boundaries
            "10.0.0.0", "10.0.0.1", "http://10.255.255.255:8096/web/",
            "172.16.0.1", "http://172.20.10.2:8096", "https://172.31.255.255:8920/jf",
            "192.168.0.1", "http://192.168.1.50:8096/", "192.168.255.254",
            // Carrier-grade NAT, which Android counts as local when it isn't a VPN's
            "http://100.64.0.1:8096", "http://100.127.255.255",
            // Link-local IPv4
            "169.254.0.1", "http://169.254.169.254:8096",
            // IPv6 ULA & link-local (with brackets, ports, uppercase, zone IDs, bare)
            "http://[fc00::1]:8096", "http://[fd12:3456:789a::1]/jf", "http://[FDFF::1]:8096",
            "http://[fe80::1]:8096", "http://[FEBF::1%eth0]:8096", "http://[fe80::1%25wlan0]:8096",
            "fe80::1", "fd00::5",
            // IPv4-mapped IPv6 (dotted, expanded, and hex forms)
            "http://[::ffff:192.168.1.2]:8096", "http://[::ffff:10.0.0.5]",
            "http://[::ffff:c0a8:0102]:8096", "http://[0:0:0:0:0:ffff:192.168.1.2]:8096",
            "http://[0:0:0:0:0:ffff:c0a8:0102]",
            // mDNS .local names (case, trailing dot, port, query, credentials)
            "http://nas.local:8096", "HTTPS://Media-Server.LOCAL.:8920/web/index.html?redirect=http://example.com",
            "http://user:pass@jellyfin.local:8096",
            // Single-label LAN hostnames
            "nas", "http://media-server:8096/jellyfin", "http://NAS.", "http://server1:8096",
            // Dotless numeric IPv4 in RFC1918
            "http://3232235777:8096", "http://0xc0a80101",
        )) {
            assertTrue(isLocalNetworkHost(local), "expected local network: $local")
        }
    }

    @Test
    fun localNetworkHostExcludesLoopbackPublicAndInvalid() {
        for (nonLocal in listOf(
            // Loopback
            "localhost", "http://localhost:8096", "http://LOCALHOST.", "http://sub.localhost:8096",
            "127.0.0.1", "http://127.0.0.1:8150", "http://127.1.2.3:8096",
            "http://[::1]:8096", "::1", "http://[0:0:0:0:0:0:0:1]:8096",
            "http://[::ffff:127.0.0.1]:8096", "http://2130706433",
            // Public IPv4 and boundaries just outside private/link-local
            "8.8.8.8", "http://1.1.1.1:8096", "http://9.255.255.255", "http://11.0.0.0",
            "http://172.15.255.255", "http://172.32.0.1",
            "http://192.167.1.1", "http://192.169.1.1",
            "http://169.253.1.1", "http://169.255.1.1",
            // Just outside 100.64/10
            "http://100.63.255.255", "http://100.128.0.1",
            // Public IPv6 and boundaries
            "http://[2001:db8::1]:8096", "http://[fbff::1]", "http://[fe00::1]", "http://[fec0::1]",
            "http://[::ffff:8.8.8.8]:8096", "http://[::]",
            "http://[::ffff:7f00:0001]", "http://[::ffff:0808:0808]", "http://[0:0:0:0:0:ffff:8.8.8.8]",
            // Public FQDNs
            "https://media.example.com", "http://media.example.com:8096", "example.com.",
            "http://example.local.com", "https://jf.home.example.org/web/",
            // Dotless numeric public / invalid / octal or hex ambiguous
            "http://134744072:8096", "http://0x08080808", "http://010.0.0.1", "http://0167772161",
            "http://0xzzzz", "http://0x",
            "http://99999999999", "http://192.168.1.999", "http://192.168.1",
            // Blank and malformed
            "", "   ", "http:///jf", "http://:8096", "http://[unclosed", "http://[fc00:zzzz::1]",
            "http://[fc00::1::2]", "http://[1:2:3:4:5:6:7:8:9]", "http://192.168.1.1:abc",
            "http://a b.com", "://192.168.1.1", "http://-badlabel", "http://badlabel-", "http://.",
            "http://192.168.1.5..", "http://nas..local",
        )) {
            assertFalse(isLocalNetworkHost(nonLocal), "expected non-local: $nonLocal")
        }
    }
}
