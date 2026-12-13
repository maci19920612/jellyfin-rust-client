package dev.jellyfinrust.client.data

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.Credentials
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.data.db.SessionDao
import dev.jellyfinrust.client.data.db.SessionEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    class NotAServer : SignInError("That address isn't a Jellyfin server.")
    class Other(message: String) : SignInError(message)
}

/** Signing in, for the sign-in screen. */
fun interface SignIn {
    suspend fun signIn(serverInput: String, username: String, password: String): Session
}

/** Holds the session, persists it, and signs in and out. Downloads are never touched here. */
class SessionRepository(
    private val dao: SessionDao,
    private val api: JellyfinApi,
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
        try {
            api.publicInfo(base)
        } catch (e: ApiException) {
            throw when (e) {
                is ApiException.Network -> SignInError.ServerUnreachable()
                else -> SignInError.NotAServer()
            }
        }
        val result = try {
            api.authenticate(base, username, password)
        } catch (e: ApiException) {
            throw when (e) {
                is ApiException.Unauthorized -> SignInError.InvalidCredentials()
                is ApiException.Network -> SignInError.ServerUnreachable()
                else -> SignInError.Other(e.message ?: "Sign-in failed.")
            }
        }
        val session = Session(base, result.serverId, result.user.id, result.user.name, result.accessToken)
        dao.upsert(session.toEntity())
        current.value = session
        return session
    }

    suspend fun signOut() {
        api.logout()
        clear()
    }

    /** The server rejected the token: forget the session without calling the server again. */
    suspend fun onUnauthorized() = clear()

    private suspend fun clear() {
        dao.clear()
        current.value = null
    }

    private fun SessionEntity.toSession() = Session(serverUrl, serverId, userId, userName, token)
    private fun Session.toEntity() = SessionEntity(0, serverUrl, serverId, userId, userName, token)
}
