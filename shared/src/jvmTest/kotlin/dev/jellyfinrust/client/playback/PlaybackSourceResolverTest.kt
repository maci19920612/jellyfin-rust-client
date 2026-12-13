package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.MediaSourceInfo
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.api.authorizationHeader
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.testing.movie
import dev.jellyfinrust.client.testing.testSession
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackSourceResolverTest {
    private val clientInfo = ClientInfo("Mac", "dev1")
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
    private val resolver = PlaybackSourceResolver(ItemSource { item }, { testSession }, clientInfo)

    @Test
    fun remoteUrlAndHeader() = runTest {
        val resolved = resolver.resolve("m1")
        assertEquals(
            PlaybackSource.Remote(
                "http://h/Videos/m1/stream?static=true&mediaSourceId=ms1",
                mapOf("Authorization" to authorizationHeader(clientInfo, "tok")),
            ),
            resolved.source,
        )
        assertEquals("ms1", resolved.mediaSourceId)
        assertEquals(item, resolved.item)
    }

    @Test
    fun externalSubtitlesMapToUrls() = runTest {
        assertEquals(
            listOf(
                ExternalSubtitle("http://h/Videos/m1/ms1/Subtitles/3/Stream.srt", "ENG (srt)", "eng"),
                ExternalSubtitle("http://h/Videos/m1/ms1/Subtitles/4/Stream.ass", "Français", "fre"),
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
        val r = PlaybackSourceResolver(ItemSource { played }, { testSession }, clientInfo)
        assertEquals(751_000, r.resolve("m1").startPositionMs)
    }

    @Test
    fun itemWithoutMediaSourcesStillStreams() = runTest {
        val r = PlaybackSourceResolver(ItemSource { movie("m2") }, { testSession }, clientInfo)
        val resolved = r.resolve("m2")
        assertEquals("http://h/Videos/m2/stream?static=true", (resolved.source as PlaybackSource.Remote).url)
        assertEquals(emptyList(), resolved.subtitles)
        assertEquals(null, resolved.mediaSourceId)
    }
}
