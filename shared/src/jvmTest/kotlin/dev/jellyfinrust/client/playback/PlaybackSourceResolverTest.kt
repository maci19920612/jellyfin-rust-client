package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.MediaSourceInfo
import dev.jellyfinrust.client.api.MediaSegmentDto
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.data.ItemSource
import dev.jellyfinrust.client.data.db.PlaybackPositionEntity
import dev.jellyfinrust.client.download.LocalMedia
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
                ExternalSubtitle("http://h/Videos/m1/ms1/Subtitles/3/Stream.srt?ApiKey=tok", "ENG (srt)", "eng", index = 3),
                ExternalSubtitle("http://h/Videos/m1/ms1/Subtitles/4/Stream.ass?ApiKey=tok", "Français", "fre", index = 4),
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

    private val downloaded = LocalMedia(
        path = "/data/downloads/m1.mkv",
        item = item,
        subtitles = listOf(dev.jellyfinrust.client.download.ExternalSubtitle(3, "/data/downloads/m1/3.srt", "eng", "ENG (srt)")),
    )

    @Test
    fun aDownloadedItemPlaysFromItsFileWithItsSavedSubtitles() = runTest {
        val resolved = PlaybackSourceResolver(ItemSource { item }, { testSession }, local = { downloaded }).resolve("m1")
        assertEquals(PlaybackSource.Local("/data/downloads/m1.mkv"), resolved.source)
        assertEquals(listOf(ExternalSubtitle("/data/downloads/m1/3.srt", "ENG (srt)", "eng", index = 3)), resolved.subtitles)
        assertEquals(751_000L, resolved.startPositionMs) // the server's position while it answers
    }

    @Test
    fun aStreamedItemCarriesItsStreamsForTheMenus() = runTest {
        assertEquals(item.mediaSources!!.single().mediaStreams, resolver.resolve("m1").streams)
    }

    @Test
    fun aDownloadedItemUsesTheStreamsSavedWithIt() = runTest {
        val saved = listOf(MediaStream(1, "Audio", "ac3", "eng", channels = 6), MediaStream(2, "Subtitle", "subrip", "hun"))
        val resolved = PlaybackSourceResolver(ItemSource { item }, { testSession }, local = { downloaded.copy(streams = saved) }).resolve("m1")
        assertEquals(saved, resolved.streams)
    }

    @Test
    fun anOldDownloadWithoutSavedStreamsTakesTheServersWhenItAnswers() = runTest {
        val resolved = PlaybackSourceResolver(ItemSource { item }, { testSession }, local = { downloaded }).resolve("m1")
        assertEquals(item.mediaSources!!.single().mediaStreams, resolved.streams)
        val offline = ItemSource { throw ApiException.Network(java.io.IOException("offline")) }
        assertEquals(emptyList(), PlaybackSourceResolver(offline, { testSession }, local = { downloaded }).resolve("m1").streams)
    }

    @Test
    fun theWebsSubtitlePreferencesTravelWithTheResolvedItem() = runTest {
        val prefs = SubtitlePrefs("hun", "Always")
        assertEquals(prefs, PlaybackSourceResolver(ItemSource { item }, { testSession }, subtitlePrefs = { prefs }).resolve("m1").subtitlePrefs)
        // A download plays with them too while the server answers.
        assertEquals(prefs, PlaybackSourceResolver(ItemSource { item }, { testSession }, local = { downloaded }, subtitlePrefs = { prefs }).resolve("m1").subtitlePrefs)
    }

    @Test
    fun withoutPreferencesTheDefaultsApplyAndAFailureToReadThemDoesNotStopPlayback() = runTest {
        assertEquals(SubtitlePrefs(), resolver.resolve("m1").subtitlePrefs)
        val failing = PlaybackSourceResolver(ItemSource { item }, { testSession }, subtitlePrefs = { throw java.io.IOException("unreadable") })
        assertEquals(SubtitlePrefs(), failing.resolve("m1").subtitlePrefs)
    }

    @Test
    fun aDownloadPlaysOfflineWithTheStoredPreferencesAndTheirSubtitleIsTheDefault() = runTest {
        val offline = ItemSource { throw ApiException.Network(java.io.IOException("offline")) }
        val saved = downloaded.copy(streams = listOf(MediaStream(1, "Audio", "aac", "eng"), MediaStream(2, "Subtitle", "subrip", "eng"), MediaStream(3, "Subtitle", "subrip", "hun")))
        val resolved = PlaybackSourceResolver(offline, { testSession }, local = { saved }, subtitlePrefs = { SubtitlePrefs("hun", "Default") }).resolve("m1")
        assertEquals(SubtitlePrefs("hun", "Default"), resolved.subtitlePrefs)
        assertEquals(3, defaultSubtitleIndex(resolved.streams, resolved.subtitlePrefs))
    }

    @Test
    fun resolvingNeverWaitsForTheServersPreferences() = runTest {
        // The store is filled in the background; a fetch that never finishes only leaves the copy it had.
        val dao = dev.jellyfinrust.client.testing.FakeKeyValueDao()
        val store = SubtitlePrefsStore(dao) { kotlinx.coroutines.awaitCancellation() }
        val online = kotlinx.coroutines.flow.MutableStateFlow(dev.jellyfinrust.client.data.ConnectionState.Online)
        store.start(backgroundScope, kotlinx.coroutines.flow.MutableStateFlow("srv" to "u1"), online)
        testScheduler.runCurrent()
        val resolver = PlaybackSourceResolver(ItemSource { item }, { testSession }, subtitlePrefs = { store.stored("srv" to "u1") })
        assertEquals(SubtitlePrefs(), resolver.resolve("m1").subtitlePrefs)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun aDownloadedItemPlaysWithoutTheServer() = runTest {
        val offline = ItemSource { throw ApiException.Network(java.io.IOException("offline")) }
        val local = PlaybackPositionEntity("s1", "u1", "m1", positionTicks = 1_000_000_000, played = false, updatedAt = 5, synced = false)
        val resolved = PlaybackSourceResolver(offline, { testSession }, local = { downloaded }, localPosition = { local }).resolve("m1")
        assertEquals(PlaybackSource.Local("/data/downloads/m1.mkv"), resolved.source)
        assertEquals(item, resolved.item)
        assertEquals(100_000L, resolved.startPositionMs) // where it was left offline
    }

    private val sheets = dev.jellyfinrust.client.api.TrickplayInfoDto(320, 180, 10, 10, 6, 10_000, 593)

    @Test
    fun aStreamedItemWithTrickplayCarriesItsSheets() = runTest {
        val withSheets = item.copy(trickplay = mapOf("ms1" to mapOf("320" to sheets)))
        val resolved = PlaybackSourceResolver(ItemSource { withSheets }, { testSession }).resolve("m1")
        assertEquals(Trickplay("http://h", "m1", "ms1", listOf(sheets)), resolved.trickplay)
        assertEquals(null, resolver.resolve("m1").trickplay)
    }

    @Test
    fun withSeveralVersionsThePlayedOnesSheetsAreUsed() = runTest {
        val twoSources = item.copy(
            mediaSources = listOf(item.mediaSources!!.first().copy(id = "ms-first"), item.mediaSources!!.first().copy(id = "m1")),
            trickplay = mapOf("m1" to mapOf("320" to sheets), "ms-first" to mapOf("160" to sheets.copy(width = 160, height = 90))),
        )
        val resolved = PlaybackSourceResolver(ItemSource { twoSources }, { testSession }).resolve("m1")
        assertEquals("ms-first", resolved.mediaSourceId)
        assertEquals("ms-first", resolved.trickplay?.mediaSourceId)
        assertEquals(listOf(160), resolved.trickplay?.sheets?.map { it.width })
    }

    @Test
    fun aDownloadShowsNoPreview() = runTest {
        // Sheets are not saved with a download, and the server may not be there: the seek bar shows no preview.
        val withSheets = item.copy(trickplay = mapOf("m1" to mapOf("320" to sheets)))
        val resolved = PlaybackSourceResolver(ItemSource { withSheets }, { testSession }, local = { downloaded }).resolve("m1")
        assertEquals(null, resolved.trickplay)
    }

    @Test
    fun withoutASessionADownloadStillPlays() = runTest {
        val resolved = PlaybackSourceResolver(ItemSource { error("not asked") }, { null }, local = { downloaded }).resolve("m1")
        assertEquals(PlaybackSource.Local("/data/downloads/m1.mkv"), resolved.source)
    }

    @Test
    fun aDownloadsSavedSegmentsComeWithItAlsoWithoutTheServer() = runTest {
        val saved = downloaded.copy(segments = listOf(MediaSegmentDto("Outro", 500_000_000, 600_000_000), MediaSegmentDto("Unknown", 0, 1)))
        val offline = ItemSource { throw ApiException.Network(java.io.IOException("offline")) }
        for (items in listOf(ItemSource { item }, offline)) {
            val resolved = PlaybackSourceResolver(items, { testSession }, local = { saved }).resolve("m1")
            assertEquals(listOf(MediaSegment(SegmentKind.Credits, 50_000, 60_000)), resolved.savedSegments)
        }
    }
}
