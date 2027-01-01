package dev.jellyfinrust.client.platform

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.result.ActivityResultLauncher
import dev.jellyfinrust.client.data.hostOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetAddress

/**
 * Android runtime permission gate for `android.permission.ACCESS_LOCAL_NETWORK` (Android 17 / API 37+).
 * On Android 16 and older this is a no-op returning [LocalNetworkPermission.Granted].
 *
 * Lives on the Application so an in-flight prompt survives activity recreation (e.g. rotation)
 * while the system dialog is on screen.
 */
class AndroidLocalNetworkAccess(context: Context) : LocalNetworkAccess {
    private val app = context.applicationContext
    override val isRequired: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN

    private val kept by lazy { app.getSharedPreferences("localNetwork", Context.MODE_PRIVATE) }

    /** Whether the user has refused, or Android turned a request down by itself, since the permission was last given. */
    private var refused: Boolean
        get() = kept.getBoolean("refused", false)
        set(value) {
            if (value != refused) kept.edit().putBoolean("refused", value).apply()
        }

    @Volatile
    private var activity: Activity? = null

    @Volatile
    private var launcher: ActivityResultLauncher<Array<String>>? = null

    private class Request(val rationaleBefore: Boolean) {
        val startedAt = SystemClock.elapsedRealtime()
        val answer = CompletableDeferred<LocalNetworkAnswer>()
    }

    @Volatile
    private var pending: Request? = null

    private val _statusFlow = MutableStateFlow(if (granted()) LocalNetworkPermission.Granted else LocalNetworkPermission.Denied)
    override val statusFlow: StateFlow<LocalNetworkPermission> = _statusFlow.asStateFlow()

    private val mutex = Mutex()

    /** Called synchronously from `MainActivity.onCreate` before STARTED so rotated callbacks never race startup. */
    fun attach(activity: Activity, launcher: ActivityResultLauncher<Array<String>>) {
        this.activity = activity
        this.launcher = launcher
        refresh()
    }

    /** Called from `MainActivity.onDestroy`; clears only the matching activity reference. */
    fun detach(activity: Activity) {
        if (this.activity === activity) {
            this.activity = null
            this.launcher = null
        }
        // Closed for good with the question open, its answer never comes, whichever activity is attached
        // by now. One that is only recreated gets the answer in its next instance.
        if (activity.isFinishing) pending?.answer?.complete(LocalNetworkAnswer(refresh(), asked = true))
    }

    /** Delivers the launcher's result; [granted] is null when Android cancelled the request. */
    fun onPermissionResult(activity: Activity, granted: Boolean?) {
        if (!isRequired) return
        val request = pending
        val rationale = activity.shouldShowRequestPermissionRationale(PERMISSION)
        val asked = wasAsked(
            granted,
            rationaleBefore = request?.rationaleBefore ?: false,
            rationaleAfter = rationale,
            refusedBefore = refused,
            tookMs = request?.let { SystemClock.elapsedRealtime() - it.startedAt } ?: Long.MAX_VALUE,
        )
        if (!asked) refused = true
        request?.answer?.complete(LocalNetworkAnswer(refresh(), asked))
    }

    /** Re-reads the permission state (e.g. when returning from system Settings). */
    fun refresh(): LocalNetworkPermission {
        val granted = granted()
        val rationale = !granted && activity?.shouldShowRequestPermissionRationale(PERMISSION) ?: false
        if (isRequired) {
            if (granted) refused = false else if (rationale) refused = true
        }
        // Only an activity can tell about the rationale: without one, what was known stands.
        if (granted || activity != null) _statusFlow.value = localNetworkPermission(granted, rationale, isRequired && refused)
        return _statusFlow.value
    }

    private fun granted() = !isRequired || app.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    override fun status(): LocalNetworkPermission = refresh()

    /** Not the changes of capabilities, which come with every change of the Wi-Fi's signal. */
    override val networkChanges: Flow<Unit> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(Unit) }
            override fun onLost(network: Network) { trySend(Unit) }
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) { trySend(Unit) }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.conflate()

    private val connectivity by lazy { app.getSystemService(ConnectivityManager::class.java) }

    override suspend fun wayTo(serverUrl: String): LocalNetworkWay {
        if (!isRequired) return LocalNetworkWay.None
        val host = hostOf(serverUrl) ?: return LocalNetworkWay.None
        val path = withContext(Dispatchers.IO) { DefaultPath(connectivity) }
        if (path.mobile) return LocalNetworkWay.None
        // A .local name isn't looked up: that needs the permission itself. Another lookup can't be
        // interrupted: one that hangs is left behind, and the name itself decides.
        val addresses = if (host.endsWith(".local")) null else {
            val lookup = CoroutineScope(Dispatchers.IO).async { resolve(host, path) }
            withTimeoutOrNull(LOOKUP_TIMEOUT_MS) { lookup.await() }
        }
        return localNetworkWay(serverUrl, addresses.orEmpty())
    }

    /** What carries the app's connections now; with no network at all, neither of these. */
    private class DefaultPath(connectivity: ConnectivityManager) {
        private val network = connectivity.activeNetwork
        private val capabilities = network?.let(connectivity::getNetworkCapabilities)
        val link = network?.let(connectivity::getLinkProperties)
        val vpn = has(NetworkCapabilities.TRANSPORT_VPN)
        private val wifiOrEthernet = has(NetworkCapabilities.TRANSPORT_WIFI) || has(NetworkCapabilities.TRANSPORT_ETHERNET)
        val lan = wifiOrEthernet && !vpn
        /** Nothing but the mobile network: what isn't a VPN's goes there too, also when a VPN runs over it. */
        private val overMobile = has(NetworkCapabilities.TRANSPORT_CELLULAR) && !wifiOrEthernet
        val mobile = overMobile && !vpn

        fun outsideLan(route: RouteInfo?) = overMobile || (vpn && route != null) // what the VPN has no route for goes past it

        private fun has(transport: Int) = capabilities?.hasTransport(transport) == true
    }

    private fun resolve(host: String, path: DefaultPath): List<ResolvedAddress> {
        val addresses = try {
            InetAddress.getAllByName(host)
        } catch (_: IOException) {
            return emptyList()
        }
        return addresses.map { address ->
            val route = path.link?.routeTo(address)
            ResolvedAddress(
                address.hostAddress.orEmpty(),
                outsideLan = path.outsideLan(route),
                onLink = path.lan && route != null && !route.isDefaultRoute && !route.hasGateway(),
            )
        }
    }

    /** The most specific route to [address]; null when there is none, or it says to keep the address out. */
    private fun LinkProperties.routeTo(address: InetAddress): RouteInfo? =
        routes.filter { it.matches(address) }.maxByOrNull { it.destination.prefixLength }
            ?.takeIf { Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || it.type == RouteInfo.RTN_UNICAST }

    override suspend fun ensureAllowed(): LocalNetworkAnswer = mutex.withLock {
        if (refresh() == LocalNetworkPermission.Granted) return LocalNetworkAnswer(LocalNetworkPermission.Granted, asked = false)
        try {
            withContext(Dispatchers.Main.immediate) {
                // Without an activity nobody can be asked, nor sent to the settings.
                val asker = launcher ?: return@withContext LocalNetworkAnswer(statusFlow.value, asked = true)
                val request = Request(rationaleBefore = activity?.shouldShowRequestPermissionRationale(PERMISSION) ?: false)
                pending = request
                asker.launch(arrayOf(PERMISSION))
                request.answer.await()
            }
        } finally {
            pending = null
        }
    }

    override fun openSettings(): Boolean {
        if (!isRequired) return false
        val target = activity ?: app
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", app.packageName, null),
        ).apply {
            if (target === app) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            target.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    companion object {
        private const val LOOKUP_TIMEOUT_MS = 5_000L
        private val PERMISSION: String
            get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
                Manifest.permission.ACCESS_LOCAL_NETWORK
            } else {
                ""
            }
    }
}
