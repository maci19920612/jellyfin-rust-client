package dev.jellyfinrust.client.api

/** Every failure of a [JellyfinApi] call. */
sealed class ApiException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unauthorized : ApiException("Not signed in, or the session has expired")
    class NotFound : ApiException("Not found on the server")
    class Http(val status: Int) : ApiException("The server answered $status")
    /** A signed-in request was redirected to another server, which (without the token) refused it. */
    class ServerMoved(val newBase: String) : ApiException("The server moved to $newBase. Sign out, then sign in with that address.")
    /** The server redirected a request that carries a password to a different address. */
    class RedirectedElsewhere(val location: String) : ApiException("The server redirected to $location")
    class Network(cause: Throwable) : ApiException("Can't reach the server", cause)
    class InvalidResponse(cause: Throwable) : ApiException("The server sent an unexpected response", cause)
}

/**
 * The server's word on what was asked for, not a failure to answer: a saved copy must not hide it.
 * Only while the server is there: some proxies answer 404 for one that is down.
 */
fun Exception.isServersWord(): Boolean = this is ApiException.NotFound || this is ApiException.ServerMoved
