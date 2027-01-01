package dev.jellyfinrust.client.platform

import dev.jellyfinrust.client.data.hostOf
import dev.jellyfinrust.client.data.isLocalNetworkHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Result of checking or requesting OS permission to reach servers on the local network. */
enum class LocalNetworkPermission {
    /** Permitted, or this platform/OS version doesn't gate local network access. */
    Granted,
    /** Denied by the user; the OS may still show the prompt again, or the user can allow it in Settings. */
    Denied,
    /** Denied and the OS won't show the prompt again; the user must allow it in Settings. */
    PermanentlyDenied,
}

/**
 * Gates access to local-network servers on platforms that require a runtime permission
 * (Android 17+ `ACCESS_LOCAL_NETWORK`). On all other platforms and older Android versions
 * this is a no-op returning [LocalNetworkPermission.Granted].
 */
interface LocalNetworkAccess {
    /** Whether this platform/OS version enforces a local-network permission. */
    val isRequired: Boolean get() = false

    /** Observed permission state; updated when a request finishes or the app returns from Settings. */
    val statusFlow: StateFlow<LocalNetworkPermission>

    /** Checks the current permission state without prompting the user. */
    fun status(): LocalNetworkPermission = statusFlow.value

    /**
     * Whether the way to the server at [serverUrl] needs the permission now, granted or not. Looks the
     * host up, off the caller's thread: a public name can lead to an address at home, and a private
     * address can be at the other end of a VPN.
     */
    suspend fun isNeededFor(serverUrl: String): Boolean = false

    /**
     * Checks permission and prompts the user if it hasn't been granted yet.
     * Only for a server that needs it ([isNeededFor]).
     */
    suspend fun ensureAllowed(): LocalNetworkPermission = LocalNetworkPermission.Granted

    /** Opens the app's system settings page so the user can allow Local Network access; returns false if unsupported. */
    fun openSettings(): Boolean = false
}

/** Default for platforms that don't require a local-network permission (desktop, iOS, Android 16 and older). */
object NoLocalNetworkAccess : LocalNetworkAccess {
    override val statusFlow: StateFlow<LocalNetworkPermission> = MutableStateFlow(LocalNetworkPermission.Granted)
}

/** An address a server's name leads to, and the way there. */
data class ResolvedAddress(
    val address: String,
    /** A VPN carries it: that isn't the local network to Android, whatever the address. */
    val throughVpn: Boolean = false,
    /** In a subnet of the Wi-Fi or Ethernet itself, which makes even a public IPv6 address local. */
    val onLink: Boolean = false,
)

/**
 * Whether Android 17 wants its local network permission for [serverUrl], whose host leads to
 * [addresses]; empty when that isn't known, which leaves the host's text to judge by.
 */
fun needsLocalNetworkPermission(serverUrl: String, addresses: List<ResolvedAddress>): Boolean {
    val host = hostOf(serverUrl) ?: return false
    // Looking such a name up already needs the permission.
    if (host.endsWith(".local") || addresses.isEmpty()) return isLocalNetworkHost(host)
    return addresses.any { !it.throughVpn && (it.onLink || isLocalNetworkHost(it.address)) }
}

/**
 * Maps an Android runtime permission result to [LocalNetworkPermission].
 * On Android 17+ (API 37), [shouldShowRationale] is true after a single denial and false once
 * the user has permanently denied it (or before any prompt has ever been shown).
 */
fun resolveLocalNetworkPermissionResult(
    granted: Boolean,
    shouldShowRationale: Boolean,
): LocalNetworkPermission = when {
    granted -> LocalNetworkPermission.Granted
    shouldShowRationale -> LocalNetworkPermission.Denied
    else -> LocalNetworkPermission.PermanentlyDenied
}
