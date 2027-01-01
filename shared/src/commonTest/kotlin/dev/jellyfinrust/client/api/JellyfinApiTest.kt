package dev.jellyfinrust.client.api

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JellyfinApiTest {
    private val requests = mutableListOf<HttpRequestData>()
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private val rejected = mutableListOf<String>()

    private fun api(
        credentials: Credentials? = Credentials("http://s:8096", "u1", "tok"),
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): JellyfinApi {
        val engine = MockEngine { request ->
            requests += request
            handler(request)
        }
        return JellyfinApi(createHttpClient(engine), ClientInfo("Mac", "dev1"), onUnauthorized = { rejected += it.token }) {
            credentials
        }
    }

    private fun body(request: HttpRequestData): String = (request.body as TextContent).text

    @Test
    fun authenticateSendsCredentialsAndHeader() = runTest {
        val api = api(credentials = null) {
            respond(
                """{"User":{"Id":"u1","Name":"admin","Extra":1},"AccessToken":"tok","ServerId":"srv"}""",
                HttpStatusCode.OK, json,
            )
        }
        val result = api.authenticate("http://s:8096", "admin", "pw").result

        assertEquals("tok", result.accessToken)
        assertEquals("u1", result.user.id)
        val request = requests.single()
        assertEquals(HttpMethod.Post, request.method)
        assertEquals("http://s:8096/Users/AuthenticateByName", request.url.toString())
        assertEquals("""{"Username":"admin","Pw":"pw"}""", body(request))
        val auth = request.headers[HttpHeaders.Authorization]!!
        assertTrue(auth.startsWith("MediaBrowser Client="), auth)
        assertFalse("Token=" in auth, auth)
    }

    @Test
    fun itemsByIdsAsksForJustThoseWithTheGridFields() = runTest {
        val api = api { respond("""{"Items":[{"Id":"m1","Name":"A"}],"TotalRecordCount":1}""", HttpStatusCode.OK, json) }
        assertEquals(listOf("m1"), api.itemsByIds(listOf("m1", "s1"), Fields.GRID).items.map { it.id })
        val url = requests.single().url
        assertEquals("/Users/u1/Items", url.encodedPath)
        assertEquals("m1,s1", url.parameters["Ids"])
        assertEquals("2", url.parameters["Limit"]) // so a server that ignores Ids can't send everything
        assertEquals("ProductionYear", url.parameters["Fields"])
        assertEquals(null, url.parameters["ParentId"])
    }

    @Test
    fun mediaSegmentsAreAskedByTheSourceAndAnOlderServerHasNone() = runTest {
        val api = api {
            respond(
                """{"Items":[{"Id":"x","ItemId":"ms1","Type":"Intro","StartTicks":10000000,"EndTicks":400000000},{"Type":"Unknown","StartTicks":0,"EndTicks":1}],"TotalRecordCount":2,"StartIndex":0}""",
                HttpStatusCode.OK, json,
            )
        }
        assertEquals(listOf(MediaSegmentDto("Intro", 10_000_000, 400_000_000), MediaSegmentDto("Unknown", 0, 1)), api.mediaSegments("ms1"))
        assertEquals("http://s:8096/MediaSegments/ms1", requests.single().url.toString())
        assertTrue(requests.single().headers[HttpHeaders.Authorization]!!.endsWith("Token=\"tok\""))
        assertFailsWith<ApiException.NotFound> { api { respond("", HttpStatusCode.NotFound) }.mediaSegments("ms1") }
    }

    @Test
    fun itemsSendsPagingAndFields() = runTest {
        val api = api { respond("""{"Items":[],"TotalRecordCount":0}""", HttpStatusCode.OK, json) }
        api.items(parentId = "lib1", includeItemTypes = listOf("Movie"), startIndex = 50, limit = 50, fields = Fields.GRID)

        val url = requests.single().url
        assertEquals("/Users/u1/Items", url.encodedPath)
        assertEquals("50", url.parameters["StartIndex"])
        assertEquals("50", url.parameters["Limit"])
        assertEquals("ProductionYear", url.parameters["Fields"])
        assertEquals("lib1", url.parameters["ParentId"])
        assertEquals("Movie", url.parameters["IncludeItemTypes"])
        assertEquals("true", url.parameters["Recursive"])
        assertTrue(requests.single().headers[HttpHeaders.Authorization]!!.endsWith("Token=\"tok\""))
    }

    @Test
    fun downloadableEpisodeIdsLeaveOutVirtualEpisodesAndAskForLittle() = runTest {
        val api = api {
            respond(
                """{"Items":[{"Id":"e1","LocationType":"FileSystem","MediaSources":[{"Id":"e1"}]},""" +
                    """{"Id":"e9","LocationType":"Virtual","MediaSources":[{"Id":"e9"}]},{"Id":"sp1","MediaSources":[{"Id":"sp1"}]}],"TotalRecordCount":3}""",
                HttpStatusCode.OK, json,
            )
        }

        // An announced episode not out yet is listed as Virtual, like a missing one: there is nothing to download.
        assertEquals(setOf("e1", "sp1"), api.downloadableEpisodeIds("s1", "season-1"))

        val url = requests.single().url
        assertEquals("/Shows/s1/Episodes", url.encodedPath)
        assertEquals("season-1", url.parameters["seasonId"])
        assertEquals("false", url.parameters["IsMissing"])
        assertEquals("0", url.parameters["StartIndex"])
        assertEquals("100", url.parameters["Limit"])
        assertEquals("MediaSources", url.parameters["Fields"], "only what the rule needs")
        assertEquals("false", url.parameters["EnableImages"])
        assertEquals("false", url.parameters["EnableUserData"])
        assertEquals("u1", url.parameters["userId"])
    }

    @Test
    fun downloadableEpisodeIdsLeaveOutEpisodesWithoutAFile() = runTest {
        val api = api {
            respond(
                """{"Items":[{"Id":"e1","LocationType":"FileSystem","MediaSources":[{"Id":"e1"}]},{"Id":"e2","LocationType":"FileSystem"}],"TotalRecordCount":2}""",
                HttpStatusCode.OK, json,
            )
        }

        // Not Virtual, but no media source: the queue skips it, so the count must too.
        assertEquals(setOf("e1"), api.downloadableEpisodeIds("s1"))
    }

    @Test
    fun downloadableEpisodeIdsPageThroughABigSeries() = runTest {
        val api = api { request ->
            val start = request.url.parameters["StartIndex"]!!.toInt()
            val limit = request.url.parameters["Limit"]!!.toInt()
            val items = (start until minOf(start + limit, 450)).joinToString(",") { "{\"Id\":\"e$it\",\"MediaSources\":[{\"Id\":\"e$it\"}]}" }
            respond("""{"Items":[$items],"TotalRecordCount":450}""", HttpStatusCode.OK, json)
        }

        assertEquals((0 until 450).map { "e$it" }.toSet(), api.downloadableEpisodeIds("s1"))

        assertEquals(listOf("0", "100", "200", "300", "400"), requests.map { it.url.parameters["StartIndex"] })
        assertEquals(null, requests.first().url.parameters["seasonId"])
    }

    @Test
    fun downloadableEpisodeIdsGoOnPastShortPagesUntilTheTotal() = runTest {
        val api = api { request ->
            val start = request.url.parameters["StartIndex"]!!.toInt()
            val limit = minOf(request.url.parameters["Limit"]!!.toInt(), 50) // a server capping Limit at 50
            val items = (start until minOf(start + limit, 120)).joinToString(",") { "{\"Id\":\"e$it\",\"MediaSources\":[{\"Id\":\"e$it\"}]}" }
            respond("""{"Items":[$items],"TotalRecordCount":120}""", HttpStatusCode.OK, json)
        }

        assertEquals((0 until 120).map { "e$it" }.toSet(), api.downloadableEpisodeIds("s1"))
        assertEquals(listOf("0", "50", "100"), requests.map { it.url.parameters["StartIndex"] })
    }

    @Test
    fun downloadableEpisodeIdsWithoutATotalStopAtAShortPage() = runTest {
        val api = api {
            val items = (0 until 30).joinToString(",") { "{\"Id\":\"e$it\",\"MediaSources\":[{\"Id\":\"e$it\"}]}" }
            respond("""{"Items":[$items]}""", HttpStatusCode.OK, json)
        }

        assertEquals(30, api.downloadableEpisodeIds("s1").size)
        assertEquals(1, requests.size)
    }

    @Test
    fun downloadableEpisodeIdsStopWhenTheServerIgnoresPaging() = runTest {
        val api = api {
            val items = (0 until 100).joinToString(",") { "{\"Id\":\"e$it\",\"MediaSources\":[{\"Id\":\"e$it\"}]}" }
            respond("""{"Items":[$items],"TotalRecordCount":450}""", HttpStatusCode.OK, json) // always the first page
        }

        assertEquals(100, api.downloadableEpisodeIds("s1").size)
        assertEquals(2, requests.size)
    }

    @Test
    fun subtitlePreferencesComeFromTheWebsDisplayPreferences() = runTest {
        val api = api {
            respond(
                """{"Id":"usersettings","Client":"web","CustomPrefs":{"subtitleLanguagePreference":"hun","subtitleMode":"Always","Other":"x"}}""",
                HttpStatusCode.OK, json,
            )
        }
        assertEquals(dev.jellyfinrust.client.playback.SubtitlePrefs("hun", "Always"), api.subtitlePrefs())
        val url = requests.single().url
        assertEquals("/DisplayPreferences/usersettings", url.encodedPath)
        assertEquals("web", url.parameters["client"])
        assertEquals("u1", url.parameters["userId"])
    }

    @Test
    fun displayPreferencesWithoutCustomPrefsMeanTheDefaults() = runTest {
        val api = api { respond("""{"Id":"usersettings"}""", HttpStatusCode.OK, json) }
        assertEquals(dev.jellyfinrust.client.playback.SubtitlePrefs(), api.subtitlePrefs())
    }

    @Test
    fun parsesItemWithUnknownFields() = runTest {
        val api = api {
            respond(
                """{"Name":"Test Movie","ServerId":"srv","Id":"i1","Type":"Movie","Unknown":{"a":1},
                   "RunTimeTicks":600000000,"ImageTags":{"Primary":"p1"},"BackdropImageTags":[],
                   "UserData":{"PlaybackPositionTicks":10,"PlayCount":0,"IsFavorite":false,"Played":false,
                     "Key":"i1","LastPlayedDate":"2026-12-01T10:00:00+00:00"},
                   "MediaSources":[{"Protocol":"File","Id":"m1","Type":"Default","Container":"mkv","Size":1234,
                     "Name":"x","SupportsTranscoding":true,"MediaStreams":[
                       {"Codec":"subrip","Type":"Subtitle","Index":2,"Language":"eng","IsExternal":true,
                        "IsDefault":false,"IsForced":false}]}]}""",
                HttpStatusCode.OK, json,
            )
        }
        val item = api.item("i1")

        assertEquals("Test Movie", item.name)
        assertEquals("Movie", item.type)
        assertEquals(600_000_000L, item.runTimeTicks)
        assertEquals("p1", item.imageTags["Primary"])
        assertEquals(10L, item.userData?.playbackPositionTicks)
        assertEquals(1234L, item.mediaSources?.single()?.size)
        assertTrue(item.mediaSources!!.single().mediaStreams.single().isExternal)
        assertEquals("/Users/u1/Items/i1", requests.single().url.encodedPath)
    }

    @Test
    fun mapsStatusCodes() = runTest {
        for ((status, expected) in listOf(
            HttpStatusCode.Unauthorized to ApiException.Unauthorized::class,
            HttpStatusCode.NotFound to ApiException.NotFound::class,
            HttpStatusCode.InternalServerError to ApiException.Http::class,
        )) {
            val api = api { respond("", status) }
            val error = assertFailsWith<ApiException> { api.item("i1") }
            assertEquals(expected, error::class)
        }
    }

    @Test
    fun mapsNetworkFailure() = runTest {
        val api = api { throw IOException("connection refused") }
        assertFailsWith<ApiException.Network> { api.userViews() }
    }

    @Test
    fun rejectedTokenCallsTheHook() = runTest {
        val api = api { respond("", HttpStatusCode.Unauthorized) }
        assertFailsWith<ApiException.Unauthorized> { api.item("i1") }
        assertEquals(listOf("tok"), rejected)
    }

    @Test
    fun signInMovedUnderANewBaseReportsThatBase() = runTest {
        val api = api(credentials = null) { request ->
            if (request.url.encodedPath == "/Users/AuthenticateByName") {
                respond("", HttpStatusCode.PermanentRedirect, headersOf(HttpHeaders.Location, "/jf/Users/AuthenticateByName"))
            } else {
                respond("""{"User":{"Id":"u1","Name":"admin"},"AccessToken":"tok","ServerId":"srv"}""", HttpStatusCode.OK, json)
            }
        }
        assertEquals("http://s:8096/jf", api.authenticate("http://s:8096", "admin", "pw").baseUrl)
    }

    @Test
    fun signInMovedToAnUnexpectedPathIsRefused() = runTest {
        val api = api(credentials = null) {
            respond("", HttpStatusCode.PermanentRedirect, headersOf(HttpHeaders.Location, "/login"))
        }
        assertFailsWith<ApiException.RedirectedElsewhere> { api.authenticate("http://s:8096", "admin", "pw") }
    }

    @Test
    fun tokenDroppedByARedirectToAnotherServerIsNotASignOut() = runTest {
        val api = api { request ->
            if (request.url.port == 8096) {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://s:8920${request.url.encodedPath}"))
            } else {
                respond("", HttpStatusCode.Unauthorized) // the client dropped the token on the way
            }
        }
        val moved = assertFailsWith<ApiException.ServerMoved> { api.item("i1") }
        assertEquals("https://s:8920", moved.newBase)
        assertTrue(rejected.isEmpty())
    }

    @Test
    fun expiredTokenSentToALoginPageOnTheSameServerSignsOut() = runTest {
        val api = api(credentials = Credentials("http://s:8096/jellyfin", "u1", "tok")) { request ->
            if (request.url.encodedPath.startsWith("/jellyfin/")) {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/login"))
            } else {
                respond("", HttpStatusCode.Unauthorized)
            }
        }
        assertFailsWith<ApiException.Unauthorized> { api.item("i1") }
        assertEquals(listOf("tok"), rejected)
    }

    @Test
    fun responsesAreReadAndParsedOffTheCallersThread() = runTest {
        val decode = CountingDispatcher()
        val api = JellyfinApi(
            createHttpClient(MockEngine { respond("""{"Id":"i1","Name":"x","Type":"Movie"}""", HttpStatusCode.OK, json) }),
            ClientInfo("Mac", "dev1"),
            decodeContext = decode,
        ) { Credentials("http://s:8096", "u1", "tok") }
        assertEquals("i1", api.item("i1").id)
        assertTrue(decode.dispatches > 0)
    }

    @Test
    fun expiredTokenAfterAnHttpsUpgradeOnTheSameHostSignsOut() = runTest {
        val api = api(credentials = Credentials("http://s", "u1", "tok")) { request ->
            if (request.url.protocol.name == "http") {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://s${request.url.encodedPath}"))
            } else {
                respond("", HttpStatusCode.Unauthorized)
            }
        }
        assertFailsWith<ApiException.Unauthorized> { api.item("i1") }
        assertTrue(requests.last().headers[HttpHeaders.Authorization]!!.contains("Token=\"tok\"")) // the token went along
        assertEquals(listOf("tok"), rejected)
    }

    @Test
    fun wrongPasswordDoesNotCallTheHook() = runTest {
        val api = api(credentials = null) { respond("", HttpStatusCode.Unauthorized) }
        assertFailsWith<ApiException.Unauthorized> { api.authenticate("http://s", "a", "b") }
        assertTrue(rejected.isEmpty())
    }

    @Test
    fun resolvedBaseIgnoresCaseAndTrailingSlash() = runTest {
        val api = api(credentials = null) { request ->
            if (request.url.protocol.name == "http") {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://s/jf/system/info/public/"))
            } else {
                respond("""{"Id":"srv"}""", HttpStatusCode.OK, json)
            }
        }
        assertEquals("https://s/jf", api.resolveServer("http://s/jf").baseUrl)
    }

    @Test
    fun ipv6BaseKeepsBrackets() = runTest {
        val api = api(credentials = null) { respond("""{"Id":"srv"}""", HttpStatusCode.OK, json) }
        assertEquals("http://[::1]:8096", api.resolveServer("http://[::1]:8096").baseUrl)
    }

    @Test
    fun resolvedBaseFallsBackToOriginalPath() = runTest {
        val api = api(credentials = null) { request ->
            if (request.url.protocol.name == "http") {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://s:8920/elsewhere"))
            } else {
                respond("""{"Id":"srv"}""", HttpStatusCode.OK, json)
            }
        }
        assertEquals("https://s:8920/jf", api.resolveServer("http://s/jf").baseUrl)
    }

    @Test
    fun nonIoFailureIsNetwork() = runTest {
        val api = api { throw IllegalStateException("bad url") }
        assertFailsWith<ApiException.Network> { api.userViews() }
    }

    @Test
    fun logoutIgnoresFailures() = runTest {
        val api = api { throw IllegalStateException("bad url") }
        api.logout()
    }

    @Test
    fun badJsonIsInvalidResponse() = runTest {
        val api = api { respond("<html>nope</html>", HttpStatusCode.OK, json) }
        assertFailsWith<ApiException.InvalidResponse> { api.publicInfo("http://s:8096") }
    }

    @Test
    fun callWithoutCredentialsFails() = runTest {
        val api = api(credentials = null) { respond("{}", HttpStatusCode.OK, json) }
        assertFailsWith<ApiException.Unauthorized> { api.userViews() }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun reportStoppedPostsBody() = runTest {
        val api = api { respond("", HttpStatusCode.NoContent) }
        api.reportStopped(PlaybackReport(itemId = "i1", positionTicks = 300, playSessionId = "ps"))

        val request = requests.single()
        assertEquals("/Sessions/Playing/Stopped", request.url.encodedPath)
        val sent = body(request)
        assertTrue("\"ItemId\":\"i1\"" in sent && "\"PositionTicks\":300" in sent, sent)
    }
}

/** Runs work on the default pool and counts how often it was asked to. */
private class CountingDispatcher : kotlinx.coroutines.CoroutineDispatcher() {
    var dispatches = 0
    override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
        dispatches++
        kotlinx.coroutines.Dispatchers.Default.dispatch(context, block)
    }
}
