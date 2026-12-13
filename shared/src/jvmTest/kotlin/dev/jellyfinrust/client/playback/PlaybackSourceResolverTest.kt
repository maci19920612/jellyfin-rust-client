package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.MediaSourceInfo
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.testSession
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PlaybackSourceResolverTest {
    private val item = movie("m1", positionTicks = 7_510_000_000).copy(
        mediaSources = listOf(
            MediaSourceInfo(
                id = "ms1", container = "mkv",
                mediaStreams = listOf(
                    MediaStream(0, "Video", "h264"),
                    MediaStream(1, "Audio", "aac"),
                    MediaStream(2, "Subtitle", "subrip", "eng", "English (embedded)"),
                    MediaStream(3, "Subtitle", "srt", "eng", title = null, displayTitle = "ENG (srt)", isExternal = true),
                    MediaStream(4, "Subtitle", "ass", "fre", "Français", isExternal = true),
                ),
            ),
        ),
    )
    private val resolver = PlaybackSourceResolver(ItemSource { item }, { testSession })

    @Test
    fun theStreamCarriesTheTokenAsApiKeyAndNoHeader() = runTest {
        val resolved = resolver.resolve("m1")
        // mpv sends its headers with every request, redirects to other hosts included; a redirect
        // target never gets the original URL's query.
        assertEquals(PlaybackSource.Remote("http://h/Videos/m1/stream?static=true&mediaSourceId=ms1&ApiKey=tok"), resolved.source)
        assertEquals("ms1", resolved.mediaSourceId)
        assertEquals(item, resolved.item)
    }

    @Test
    fun aServerUnderAPathGetsItsUrlsWithTheToken() = runTest {
        val session = testSession.copy(serverUrl = "https://host/jellyfin")
        val resolved = PlaybackSourceResolver(ItemSource { item }, { session }).resolve("m1")
        assertEquals("https://host/jellyfin/Videos/m1/stream?static=true&mediaSourceId=ms1&ApiKey=tok", (resolved.source as PlaybackSource.Remote).url)
        assertEquals("https://host/jellyfin/Videos/m1/ms1/Subtitles/3/Stream.srt?ApiKey=tok", resolved.subtitles.first().uri)
    }

    @Test
    fun anIdThatWouldLeaveTheServersPathGetsNoToken() = runTest {
        val session = testSession.copy(serverUrl = "https://host/jellyfin")
        val escaping = item.copy(id = "../../other-app")
        assertFailsWith<ApiException.InvalidResponse> { PlaybackSourceResolver(ItemSource { escaping }, { session }).resolve("x") }
        // A media source id only escapes in the subtitles' path; the stream still plays without them.
        val oddSource = item.copy(mediaSources = item.mediaSources!!.map { it.copy(id = "../../other-app") })
        val resolved = PlaybackSourceResolver(ItemSource { oddSource }, { session }).resolve("m1")
        assertEquals(emptyList(), resolved.subtitles)
        assertTrue((resolved.source as PlaybackSource.Remote).url.endsWith("&ApiKey=tok"))
    }

    @Test
    fun externalSubtitlesMapToUrls() = runTest {
        assertEquals(
            listOf(
                ExternalSubtitle("http://h/Videos/m1/ms1/Subtitles/3/Stream.srt?ApiKey=tok", "ENG (srt)", "eng"),
                ExternalSubtitle("http://h/Videos/m1/ms1/Subtitles/4/Stream.ass?ApiKey=tok", "Français", "fre"),
            ),
            resolver.resolve("m1").subtitles,
        )
    }

    @Test
    fun startPositionFromTicks() = runTest {
        assertEquals(751_000, resolver.resolve("m1").startPositionMs)
    }

    @Test
    fun aPlayedItemWithAPositionResumesFromIt() = runTest {
        val played = item.copy(userData = UserItemDataDto(playbackPositionTicks = 7_510_000_000, played = true))
        val r = PlaybackSourceResolver(ItemSource { played }, { testSession })
        assertEquals(751_000, r.resolve("m1").startPositionMs)
    }

    @Test
    fun itemWithoutMediaSourcesStillStreams() = runTest {
        val r = PlaybackSourceResolver(ItemSource { movie("m2") }, { testSession })
        val resolved = r.resolve("m2")
        assertEquals("http://h/Videos/m2/stream?static=true&ApiKey=tok", (resolved.source as PlaybackSource.Remote).url)
        assertEquals(emptyList(), resolved.subtitles)
        assertEquals(null, resolved.mediaSourceId)
    }
}
