package dev.jellyfinrust.client.ui.images

import dev.jellyfinrust.client.api.createHttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ImageLoadingTest {
    @Test
    fun authIsAddedOnlyForTheSessionServer() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val base = createHttpClient(MockEngine { seen += it; respond("") })
        val client = imageHttpClient(base) { url -> if (url.startsWith("http://h:8096/")) "MediaBrowser Token=\"t\"" else null }

        client.get("http://h:8096/Items/i1/Images/Primary")
        client.get("http://elsewhere/x.jpg")

        assertEquals("MediaBrowser Token=\"t\"", seen[0].headers[HttpHeaders.Authorization])
        assertNull(seen[1].headers[HttpHeaders.Authorization])
    }

    @Test
    fun tokenIsNotCarriedThroughARedirectToAnotherHost() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val base = createHttpClient(
            MockEngine { request ->
                seen += request
                if (request.url.host == "h") {
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://cdn.example.com/poster.jpg"))
                } else {
                    respond("")
                }
            },
        )
        val client = imageHttpClient(base) { url -> if (url.startsWith("http://h:8096/")) "MediaBrowser Token=\"t\"" else null }

        client.get("http://h:8096/Items/i1/Images/Primary")

        assertEquals(listOf("h", "cdn.example.com"), seen.map { it.url.host })
        assertNull(seen[1].headers[HttpHeaders.Authorization])
    }

    @Test
    fun tokenIsNotCarriedThroughARedirectOutOfTheServersPath() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val base = createHttpClient(
            MockEngine { request ->
                seen += request
                if (request.url.encodedPath.startsWith("/jellyfin/")) {
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/other-app/x.jpg"))
                } else {
                    respond("")
                }
            },
        )
        val client = imageHttpClient(base) { url -> if (url.startsWith("https://host/jellyfin/")) "MediaBrowser Token=\"t\"" else null }

        client.get("https://host/jellyfin/Items/i1/Images/Primary")

        assertEquals(listOf("/jellyfin/Items/i1/Images/Primary", "/other-app/x.jpg"), seen.map { it.url.encodedPath })
        assertNull(seen[1].headers[HttpHeaders.Authorization])
    }
}
