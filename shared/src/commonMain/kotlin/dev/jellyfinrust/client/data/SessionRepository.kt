package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.Credentials
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.ResolvedServer
import dev.jellyfinrust.client.data.db.SessionDao
import dev.jellyfinrust.client.data.db.SessionEntity
import dev.jellyfinrust.client.platform.LocalNetworkAccess
import dev.jellyfinrust.client.platform.LocalNetworkPermission
import dev.jellyfinrust.client.platform.LocalNetworkWay
import dev.jellyfinrust.client.platform.NoLocalNetworkAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** The signed-in user on one server. */
data class Session(
    val serverUrl: String,
    val serverId: String,
    val userId: String,
    val userName: String,
    val token: String,
)

fun Session.credentials() = Credentials(serverUrl, userId, token)

/** Why signing in failed, in terms the sign-in screen can show. */
sealed class SignInError(message: String) : Exception(message) {
    class InvalidCredentials : SignInError("Wrong username or password.")
    class ServerUnreachable : SignInError("Can't reach the server. Check the address.")
    /**
     * The OS blocked access to the local network (Android 17+ `ACCESS_LOCAL_NETWORK`). Android's
     * settings show that permission under its group's name, "Nearby devices".
     */
    class LocalNetworkDenied(val permanentlyDenied: Boolean) : SignInError(
        if (permanentlyDenied) {
            "Android blocks this app's access to the local network, so this server can't be reached. Allow Nearby devices in Settings > Apps > Jellyfin Rust > Permissions, then sign in again."
        } else {
            "This server is on the local network, which Android lets the app reach only with your permission. Sign in again and allow it, or allow Nearby devices in Settings > Apps > Jellyfin Rust > Permissions."
        },
    )
    class NotAServer : SignInError("That address isn't a Jellyfin server.")
    class Other(message: String) : SignInError(message)
    /** The address is right but the server turned the sign-in down (a disabled account, a 5xx). */
    class Refused(status: Int) : SignInError(
        when {
            status == 429 -> "Too many sign-in attempts. Wait a minute, then try again."
            status >= 500 -> "The server couldn't sign you in (error $status). Try again later."
            else -> "This account isn't allowed to sign in. Ask the server's admin."
        },
    )
}

/** Signing in, for the sign-in screen. */
fun interface SignIn {
    suspend fun signIn(serverInput: String, username: String, password: String): Session
}

/** Holds the session, persists it, and signs in and out. Downloads are never touched here. */
class SessionRepository(
    private val dao: SessionDao,
    private val api: JellyfinApi,
    private val localNetworkAccess: LocalNetworkAccess = NoLocalNetworkAccess,
) : SignIn {
    private val current = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = current.asStateFlow()

    suspend fun load() {
        current.value = dao.get()?.toSession()
    }

    override suspend fun signIn(serverInput: String, username: String, password: String): Session {
        val base = try {
            normalizeServerUrl(serverInput)
        } catch (e: IllegalArgumentException) {
            throw SignInError.Other(e.message ?: "Enter a server address")
        }
        val way = missingLocalNetwork(base)
        if (way != LocalNetworkWay.None) {
            val permission = localNetworkAccess.ensureAllowed().permission
            // Refused, but with another address there is still something to try.
            if (permission != LocalNetworkPermission.Granted && way == LocalNetworkWay.Only) throw localNetworkDenied(permission)
        }
        val resolved = try {
            resolveTyped(base)
        } catch (e: ApiException) {
            throw when {
                e is ApiException.Network -> unreachableOrDenied(base)
                // The HTTP client refuses to follow https to http, which leaves the redirect itself here.
                e is ApiException.Http && e.status in 300..399 && base.startsWith("https://") -> insecureRedirect()
                else -> SignInError.NotAServer()
            }
        }
        val server = resolved.baseUrl
        if (base.startsWith("https://") && !server.startsWith("https://")) throw insecureRedirect()
        // The password goes only where the user typed, or to https on that same host.
        val upgrade = base.startsWith("http://") && server.startsWith("https://") && sameHost(server, base)
        if (!sameOrigin(server, base) && !upgrade) {
            throw SignInError.Other("The server moved to $server. Type that address to sign in there.")
        }
        val authenticated = try {
            api.authenticate(server, username, password)
        } catch (e: ApiException) {
            throw when (e) {
                is ApiException.Unauthorized -> SignInError.InvalidCredentials()
                is ApiException.Network -> unreachableOrDenied(base)
                is ApiException.RedirectedElsewhere -> SignInError.Other("The server sent sign-in to another address. Sign-in stopped.")
                // Turned down at a working address: a disabled account (403), too many tries, a 5xx.
                is ApiException.Http -> if (e.status == 403 || e.status == 429 || e.status >= 500) {
                    SignInError.Refused(e.status)
                } else {
                    SignInError.Other(e.message ?: "Sign-in failed.")
                }
                // No sign-in endpoint or an unreadable reply: something about the address.
                else -> SignInError.Other(e.message ?: "Sign-in failed.")
            }
        }
        val result = authenticated.result
        val serverId = result.serverId.ifEmpty { resolved.info.id }
        if (serverId.isEmpty()) throw SignInError.NotAServer()
        val session = Session(authenticated.baseUrl, serverId, result.user.id, result.user.name, result.accessToken)
        dao.upsert(session.toEntity())
        current.value = session
        return session
    }

    /**
     * Resolves the address as typed. If it plainly isn't a server (nothing there, or a page that isn't
     * Jellyfin) and looks like a pasted web UI page (`…/web/<route>`), checks the address above that
     * `/web` folder only to suggest it: the password goes nowhere the user didn't type, since another
     * server may answer higher up on the same host.
     */
    private suspend fun resolveTyped(base: String): ResolvedServer = try {
        api.resolveServer(base)
    } catch (e: ApiException) {
        val fallback = webUiFallback(base)
        val notAServer = e is ApiException.NotFound || e is ApiException.InvalidResponse
        if (fallback == null || !notAServer) throw e
        try {
            api.resolveServer(fallback)
        } catch (_: ApiException) {
            throw e
        }
        throw SignInError.Other("There's no server at $base, but there is one at $fallback. Type that address to sign in there.")
    }

    /** Signs out at once; telling the server happens afterwards and never holds up the UI. */
    /**
     * Ends [ended], the session shown when the user asked to sign out. If a newer session has
     * replaced it since, that one is left alone; the server is still told to end the old token,
     * after [beforeLogout] (which lets reports made with that token go out first).
     */
    suspend fun signOut(ended: Session? = current.value, beforeLogout: suspend () -> Unit = {}) {
        if (ended == null) return
        if (current.value?.token == ended.token) {
            try {
                clear()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The session is gone for this run either way; a stored copy can't be helped now.
                println("Couldn't clear the stored session: ${e.message}")
            }
        }
        beforeLogout()
        api.logout(ended.credentials())
    }

    /**
     * The server rejected [rejectedToken]: forget the session without calling the server again,
     * unless a newer session has replaced it since the request was sent.
     */
    suspend fun onUnauthorized(rejectedToken: String) {
        if (current.value?.token != rejectedToken) return
        try {
            clear()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            println("Couldn't clear the stored session: ${e.message}")
        }
    }

    /**
     * Not cancellable: the session going away stops work that may be the caller (a download that hit
     * a 401), and a half-done clear would bring the rejected session back at the next launch.
     */
    private suspend fun clear() = withContext(NonCancellable) {
        current.value = null
        dao.clear()
    }

    private fun sameHost(a: String, b: String): Boolean = try {
        io.ktor.http.Url(a).host.equals(io.ktor.http.Url(b).host, ignoreCase = true)
    } catch (e: Exception) {
        false
    }

    /** How far [base] is out of reach for want of the permission; no lookup while that is granted. */
    private suspend fun missingLocalNetwork(base: String): LocalNetworkWay =
        if (localNetworkAccess.status() == LocalNetworkPermission.Granted) LocalNetworkWay.None else localNetworkAccess.wayTo(base)

    private suspend fun unreachableOrDenied(base: String): SignInError =
        if (missingLocalNetwork(base) == LocalNetworkWay.None) SignInError.ServerUnreachable() else localNetworkDenied(localNetworkAccess.status())

    private fun localNetworkDenied(permission: LocalNetworkPermission) =
        SignInError.LocalNetworkDenied(permanentlyDenied = permission == LocalNetworkPermission.PermanentlyDenied)

    private fun insecureRedirect() = SignInError.Other("The server redirected to an insecure http:// address. Sign-in stopped.")

    private fun SessionEntity.toSession() = Session(serverUrl, serverId, userId, userName, token)
    private fun Session.toEntity() = SessionEntity(0, serverUrl, serverId, userId, userName, token)
}
