package dev.jellyfinrust.client.platform

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.result.ActivityResultLauncher
import kotlinx.coroutines.CancellationException
import dev.jellyfinrust.client.data.hostOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    private val _statusFlow = MutableStateFlow(readStatus(activity = null, previous = LocalNetworkPermission.Denied))
    override val statusFlow: StateFlow<LocalNetworkPermission> = _statusFlow.asStateFlow()

    @Volatile
    private var activity: Activity? = null

    @Volatile
    private var launcher: ActivityResultLauncher<String>? = null

    @Volatile
    private var pending: CompletableDeferred<LocalNetworkPermission>? = null

    @Volatile
    private var hasCompletedRequest: Boolean = false

    private val mutex = Mutex()

    /** Called synchronously from `MainActivity.onCreate` before STARTED so rotated callbacks never race startup. */
    fun attach(activity: Activity, launcher: ActivityResultLauncher<String>) {
        this.activity = activity
        this.launcher = launcher
        refresh()
    }

    /** Called from `MainActivity.onDestroy`; clears only the matching activity reference. */
    fun detach(activity: Activity) {
        if (this.activity === activity) {
            this.activity = null
            this.launcher = null
            // Closed for good with the question open, its answer never comes. A recreated one gets it instead.
            if (activity.isFinishing) pending?.complete(refresh())
        }
    }

    /** Delivers the result of the `ActivityResultContracts.RequestPermission` launcher. */
    fun onPermissionResult(activity: Activity, granted: Boolean) {
        val result = if (!isRequired) {
            LocalNetworkPermission.Granted
        } else {
            hasCompletedRequest = true
            val showRationale = activity.shouldShowRequestPermissionRationale(PERMISSION)
            resolveLocalNetworkPermissionResult(granted, showRationale)
        }
        _statusFlow.value = result
        pending?.complete(result)
    }

    /** Re-reads the permission state (e.g. when returning from system Settings). */
    fun refresh(): LocalNetworkPermission {
        val next = readStatus(activity, _statusFlow.value)
        _statusFlow.value = next
        return next
    }

    override fun status(): LocalNetworkPermission = refresh()

    override suspend fun isNeededFor(serverUrl: String): Boolean {
        if (!isRequired) return false
        val host = hostOf(serverUrl) ?: return false
        if (host.endsWith(".local")) return true // its lookup needs the permission
        // A lookup can't be interrupted: one that hangs is left behind, and the name itself decides.
        val lookup = CoroutineScope(Dispatchers.IO).async { resolve(host) }
        return needsLocalNetworkPermission(serverUrl, withTimeoutOrNull(LOOKUP_TIMEOUT_MS) { lookup.await() }.orEmpty())
    }

    private fun resolve(host: String): List<ResolvedAddress> {
        val addresses = try {
            InetAddress.getAllByName(host)
        } catch (_: IOException) {
            return emptyList()
        }
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val network = connectivity?.activeNetwork
        val link = network?.let(connectivity::getLinkProperties)
        val transports = network?.let(connectivity::getNetworkCapabilities)
        val vpn = transports?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val lan = !vpn && (transports?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            transports?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true)
        return addresses.map { address ->
            val route = link?.routeTo(address)
            ResolvedAddress(
                address.hostAddress.orEmpty(),
                throughVpn = vpn && route != null, // what the VPN has no route for goes past it
                onLink = lan && route != null && !route.isDefaultRoute && !route.hasGateway(),
            )
        }
    }

    /** The most specific route to [address]; null when there is none, or it says to keep the address out. */
    private fun LinkProperties.routeTo(address: InetAddress): RouteInfo? =
        routes.filter { it.matches(address) }.maxByOrNull { it.destination.prefixLength }
            ?.takeIf { Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || it.type == RouteInfo.RTN_UNICAST }

    override suspend fun ensureAllowed(): LocalNetworkPermission {
        if (!isRequired) return LocalNetworkPermission.Granted
        return mutex.withLock {
            if (refresh() == LocalNetworkPermission.Granted) return@withLock LocalNetworkPermission.Granted
            val activeLauncher = launcher ?: return@withLock _statusFlow.value
            val deferred = CompletableDeferred<LocalNetworkPermission>()
            pending = deferred
            try {
                withContext(Dispatchers.Main.immediate) {
                    if (refresh() == LocalNetworkPermission.Granted) {
                        deferred.complete(LocalNetworkPermission.Granted)
                    } else {
                        activeLauncher.launch(PERMISSION)
                    }
                }
                deferred.await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                refresh()
            } finally {
                if (pending === deferred) pending = null
            }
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

    private fun readStatus(activity: Activity?, previous: LocalNetworkPermission): LocalNetworkPermission {
        if (!isRequired) return LocalNetworkPermission.Granted
        val granted = app.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
        if (granted) return LocalNetworkPermission.Granted
        if (hasCompletedRequest && activity != null) {
            return resolveLocalNetworkPermissionResult(
                granted = false,
                shouldShowRationale = activity.shouldShowRequestPermissionRationale(PERMISSION),
            )
        }
        return if (previous == LocalNetworkPermission.PermanentlyDenied) {
            LocalNetworkPermission.PermanentlyDenied
        } else {
            LocalNetworkPermission.Denied
        }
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
