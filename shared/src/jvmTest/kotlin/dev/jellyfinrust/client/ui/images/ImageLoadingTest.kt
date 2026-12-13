package dev.jellyfinrust.client.ui.images

import dev.jellyfinrust.client.api.createHttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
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
}
