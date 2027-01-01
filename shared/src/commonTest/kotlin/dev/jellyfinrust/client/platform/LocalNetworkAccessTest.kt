package dev.jellyfinrust.client.platform

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalNetworkAccessTest {
    @Test
    fun noLocalNetworkAccessIsANoOpReturningGranted() = runTest {
        assertFalse(NoLocalNetworkAccess.isRequired)
        assertEquals(LocalNetworkPermission.Granted, NoLocalNetworkAccess.status())
        assertEquals(LocalNetworkPermission.Granted, NoLocalNetworkAccess.statusFlow.value)
        assertEquals(LocalNetworkPermission.Granted, NoLocalNetworkAccess.ensureAllowed().permission)
        assertFalse(NoLocalNetworkAccess.openSettings())
        assertEquals(LocalNetworkWay.None, NoLocalNetworkAccess.wayTo("http://192.168.1.10:8096"))
    }

    private fun needed(url: String, vararg addresses: ResolvedAddress) = localNetworkWay(url, addresses.toList()) != LocalNetworkWay.None

    @Test
    fun whereANameLeadsDecides() {
        assertTrue(needed("https://media.example.com", ResolvedAddress("192.168.1.10")))
        assertFalse(needed("https://media.example.com", ResolvedAddress("8.8.8.8")))
        assertTrue(needed("https://media.example.com", ResolvedAddress("8.8.8.8"), ResolvedAddress("fe80::1%wlan0")))
        assertFalse(needed("http://media:8096", ResolvedAddress("8.8.8.8")))
        assertFalse(needed("http://localhost:8096", ResolvedAddress("127.0.0.1"), ResolvedAddress("::1")))
        // A public IPv6 address in the home network's own subnet.
        assertTrue(needed("https://media.example.com", ResolvedAddress("2001:db8::5", onLink = true)))
        assertFalse(needed("https://media.example.com", ResolvedAddress("2001:db8::5")))
    }

    @Test
    fun aVpnOrTheMobileNetworkIsNotTheLocalNetwork() {
        assertFalse(needed("http://192.168.1.10:8096", ResolvedAddress("192.168.1.10", outsideLan = true)))
        assertFalse(needed("http://nas:8096", ResolvedAddress("100.101.102.103", outsideLan = true)))
        assertTrue(needed("http://100.101.102.103:8096", ResolvedAddress("100.101.102.103")))
    }

    @Test
    fun aNameThatCannotBeLookedUpIsJudgedByItself() {
        assertTrue(needed("http://nas:8096"))
        assertTrue(needed("http://nas.local:8096"))
        assertTrue(needed("http://nas.local:8096", ResolvedAddress("8.8.8.8")))
        assertFalse(needed("https://media.example.com"))
        assertFalse(needed("not a host"))
    }

    @Test
    fun anotherAddressMayDoWithoutTheLocalNetwork() {
        val home = ResolvedAddress("192.168.1.10")
        val internet = ResolvedAddress("8.8.8.8")
        assertEquals(LocalNetworkWay.Some, localNetworkWay("https://media.example.com", listOf(home, internet)))
        assertEquals(LocalNetworkWay.Only, localNetworkWay("https://media.example.com", listOf(home, home)))
        assertEquals(LocalNetworkWay.None, localNetworkWay("https://media.example.com", listOf(internet)))
    }

    @Test
    fun onlyARefusalOnRecordMakesItPermanent() {
        fun state(granted: Boolean = false, rationale: Boolean = false, refused: Boolean = false) = localNetworkPermission(granted, rationale, refused)
        assertEquals(LocalNetworkPermission.Denied, state()) // never asked, or the question was dismissed
        assertEquals(LocalNetworkPermission.Denied, state(rationale = true, refused = true)) // refused once: Android asks again
        assertEquals(LocalNetworkPermission.PermanentlyDenied, state(refused = true))
        assertEquals(LocalNetworkPermission.Granted, state(granted = true, refused = true))
    }

    @Test
    fun aRequestAndroidTurnsDownByItselfIsTold() {
        fun asked(granted: Boolean?, before: Boolean = false, after: Boolean = false, refused: Boolean = false, tookMs: Long = 2_000) =
            wasAsked(granted, before, after, refused, tookMs)
        assertTrue(asked(granted = true))
        assertTrue(asked(granted = false), "the first question, dismissed")
        assertTrue(asked(granted = false, after = true, refused = true), "the first refusal")
        assertTrue(asked(granted = false, before = true, refused = true), "the final refusal")
        assertTrue(asked(granted = null, tookMs = 10), "a cancelled request")
        assertFalse(asked(granted = false, refused = true), "after the final refusal, however slow the device")
        assertFalse(asked(granted = false, tookMs = 50), "turned down with nothing on record")
    }
}
