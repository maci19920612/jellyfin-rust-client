package dev.jellyfinrust.client.api

/** Every failure of a [JellyfinApi] call. */
sealed class ApiException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unauthorized : ApiException("Not signed in, or the session has expired")
    class NotFound : ApiException("Not found on the server")
    class Http(val status: Int) : ApiException("The server answered $status")
    class Network(cause: Throwable) : ApiException("Can't reach the server", cause)
    class InvalidResponse(cause: Throwable) : ApiException("The server sent an unexpected response", cause)
}
