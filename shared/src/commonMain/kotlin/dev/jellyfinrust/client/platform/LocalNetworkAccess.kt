package dev.jellyfinrust.client.platform

import dev.jellyfinrust.client.data.hostOf
import dev.jellyfinrust.client.data.isLocalNetworkHost
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/** The OS permission to reach servers on the local network. */
enum class LocalNetworkPermission {
    /** Permitted, or this platform/OS version doesn't gate local network access. */
    Granted,
    /** Not given (yet); the OS will probably ask the user when the app requests it. */
    Denied,
    /** Refused, and the OS has stopped asking as far as the app can tell; the user can allow it in Settings. */
    PermanentlyDenied,
}

/** What came of a request; [asked] is false when the OS turned it down without showing its question. */
data class LocalNetworkAnswer(val permission: LocalNetworkPermission, val asked: Boolean)

/** Whether the way to a server leads over the local network. */
enum class LocalNetworkWay {
    None,
    /** One of its addresses is local; another may do without the permission. */
    Some,
    Only,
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

    /** When the way to a server may have changed: the device joined or left a network. */
    val networkChanges: Flow<Unit> get() = emptyFlow()

    /**
     * Whether reaching [serverUrl] takes the local network now, permitted or not. Looks the host up,
     * off the caller's thread: a public name can lead to an address at home, and a private address
     * can be at the other end of a VPN.
     */
    suspend fun wayTo(serverUrl: String): LocalNetworkWay = LocalNetworkWay.None

    /**
     * Prompts the user unless the permission is there already. Only for a server that needs it
     * ([wayTo]). The OS is always requested, also after refusals: only it knows whether it still asks.
     */
    suspend fun ensureAllowed(): LocalNetworkAnswer = LocalNetworkAnswer(LocalNetworkPermission.Granted, asked = false)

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
    /** A VPN or the mobile network carries it: that isn't the local network to Android, whatever the address. */
    val outsideLan: Boolean = false,
    /** In a subnet of the Wi-Fi or Ethernet itself, which makes even a public IPv6 address local. */
    val onLink: Boolean = false,
)

/**
 * Whether the way to [serverUrl], whose host leads to [addresses], is one Android 17 wants its local
 * network permission for. Empty [addresses] are unknown ones: the host's text decides then.
 */
fun localNetworkWay(serverUrl: String, addresses: List<ResolvedAddress>): LocalNetworkWay {
    val host = hostOf(serverUrl) ?: return LocalNetworkWay.None
    // Looking a .local name up already needs the permission.
    if (host.endsWith(".local") || addresses.isEmpty()) return if (isLocalNetworkHost(host)) LocalNetworkWay.Only else LocalNetworkWay.None
    val local = addresses.count { !it.outsideLan && (it.onLink || isLocalNetworkHost(it.address)) }
    return when (local) {
        0 -> LocalNetworkWay.None
        addresses.size -> LocalNetworkWay.Only
        else -> LocalNetworkWay.Some
    }
}

/**
 * The permission as Android shows it to the app. Android tells only whether to explain the request
 * first ([rationale]), which it wants between a first refusal and a final one: without it, the
 * question may never have been shown, or was dismissed, unless a refusal is on record ([refused]).
 */
fun localNetworkPermission(granted: Boolean, rationale: Boolean, refused: Boolean): LocalNetworkPermission = when {
    granted -> LocalNetworkPermission.Granted
    refused && !rationale -> LocalNetworkPermission.PermanentlyDenied
    else -> LocalNetworkPermission.Denied
}

/**
 * Whether Android showed its question for a request. One it turned down by itself changes nothing
 * about the rationale, and comes back at once or follows a refusal on record. [granted] is null when the
 * request was cancelled.
 */
fun wasAsked(granted: Boolean?, rationaleBefore: Boolean, rationaleAfter: Boolean, refusedBefore: Boolean, tookMs: Long): Boolean =
    granted != false || rationaleBefore || rationaleAfter || !(refusedBefore || tookMs < FASTEST_ANSWER_MS)

/** Nobody reads a question and answers it sooner. */
private const val FASTEST_ANSWER_MS = 500L
