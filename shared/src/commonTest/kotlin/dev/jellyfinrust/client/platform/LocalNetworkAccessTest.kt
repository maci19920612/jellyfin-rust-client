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
        assertEquals(LocalNetworkPermission.Granted, NoLocalNetworkAccess.ensureAllowed())
        assertFalse(NoLocalNetworkAccess.openSettings())
        assertFalse(NoLocalNetworkAccess.isNeededFor("http://192.168.1.10:8096"))
    }

    private fun needed(url: String, vararg addresses: ResolvedAddress) = needsLocalNetworkPermission(url, addresses.toList())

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
    fun aVpnIsNotTheLocalNetwork() {
        assertFalse(needed("http://192.168.1.10:8096", ResolvedAddress("192.168.1.10", throughVpn = true)))
        assertFalse(needed("http://nas:8096", ResolvedAddress("100.101.102.103", throughVpn = true)))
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
    fun permissionResultDistinguishesGrantedDeniedAndPermanent() {
        assertEquals(LocalNetworkPermission.Granted, resolveLocalNetworkPermissionResult(granted = true, shouldShowRationale = false))
        assertEquals(LocalNetworkPermission.Granted, resolveLocalNetworkPermissionResult(granted = true, shouldShowRationale = true))
        assertEquals(LocalNetworkPermission.Denied, resolveLocalNetworkPermissionResult(granted = false, shouldShowRationale = true))
        assertEquals(LocalNetworkPermission.PermanentlyDenied, resolveLocalNetworkPermissionResult(granted = false, shouldShowRationale = false))
    }
}
