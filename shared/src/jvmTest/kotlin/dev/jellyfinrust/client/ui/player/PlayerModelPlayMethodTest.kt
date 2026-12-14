package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackChoice
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.movie
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A file the device direct plays and then can't decode is played again as a server transcode; a transcode chooses its audio by asking again. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerModelPlayMethodTest {
    private val fake = FakeVideoPlayer()
    private val streams = listOf(
        MediaStream(0, "Video", "hevc"),
        MediaStream(1, "Audio", "eac3", "eng", channels = 6),
        MediaStream(2, "Audio", "aac", "hun", isDefault = true, channels = 2),
    )
    private val direct = ResolvedPlayback(
        movie("m1", "Test Movie"), PlaybackSource.Remote("http://h/direct"), emptyList(), 5_000, "ms1",
        streams = streams, playMethod = PlayMethod.DirectPlay, playSessionId = "ps-direct",
    )
    private val transcoded = direct.copy(source = PlaybackSource.Remote("http://h/master.m3u8"), playMethod = PlayMethod.Transcode, playSessionId = "ps-hls", audioStreamIndex = 2)

    private class Recorder : PlaybackResolver {
        val choices = mutableListOf<PlaybackChoice>()
        var onChoice: (PlaybackChoice) -> ResolvedPlayback = { error("no answer") }
        var first: ResolvedPlayback? = null
        override suspend fun resolve(itemId: String) = first!!
        override suspend fun resolveWith(itemId: String, choice: PlaybackChoice): ResolvedPlayback {
            choices += choice
            return onChoice(choice)
        }
    }

    private val events = mutableListOf<String>()
    private val reporter = object : PlaybackReporting {
        override fun begin(item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long, playMethod: PlayMethod, playSessionId: String?) {
            events += "begin $playMethod $playSessionId at=$startPositionMs"
        }
        override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) = Unit
        override fun end(positionMs: Long, durationMs: Long, ended: Boolean) {
            events += "end $positionMs"
        }
    }

    private fun TestScope.model(resolver: PlaybackResolver): PlayerModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job])
        return PlayerModel("m1", resolver, { fake }, reporter, context = context, io = dispatcher)
    }

    private fun state(status: PlayerStatus, positionMs: Long = 0, decodeFailure: Boolean = false, audio: List<dev.jellyfinrust.client.playback.Track> = emptyList()) {
        fake.state.value = PlayerState(status = status, positionMs = positionMs, durationMs = 60_000, error = if (status == PlayerStatus.Error) "Playback failed: DECODING_FAILED" else null, decodeFailure = decodeFailure, audioTracks = audio)
    }

    private fun Recorder.starts(first: ResolvedPlayback, then: ResolvedPlayback) {
        this.first = first
        onChoice = { then }
    }

    @Test
    fun aDecodeFailureOfADirectPlayMovesToATranscodeAtTheSamePositionWithoutAnError() = runTest {
        val resolver = Recorder().also { it.starts(direct, transcoded) }
        val m = model(resolver)
        runCurrent()
        state(PlayerStatus.Playing, positionMs = 42_000)
        runCurrent()
        state(PlayerStatus.Error, positionMs = 42_500, decodeFailure = true)
        runCurrent()

        assertEquals(listOf(PlaybackChoice(afterDecodeFailure = true)), resolver.choices)
        assertEquals(Triple(transcoded.source, transcoded.subtitles, 42_000L), fake.opened)
        assertNull(m.ui.value.error)
        // The direct play ends where it got, and the transcode starts there under its own session.
        assertEquals(listOf("begin DirectPlay ps-direct at=5000", "end 42000", "begin Transcode ps-hls at=42000"), events)
        m.dispose()
    }

    @Test
    fun aFailureBeforeAnythingPlayedStartsTheTranscodeAtTheResumePoint() = runTest {
        val resolver = Recorder().also { it.starts(direct, transcoded) }
        val m = model(resolver)
        runCurrent()
        state(PlayerStatus.Error, decodeFailure = true)
        runCurrent()
        assertEquals(5_000L, fake.opened?.third)
        m.dispose()
    }

    @Test
    fun theSwitchHappensOnceAndALaterFailureIsShown() = runTest {
        val resolver = Recorder().also { it.starts(direct, transcoded) }
        val m = model(resolver)
        runCurrent()
        state(PlayerStatus.Error, positionMs = 1_000, decodeFailure = true)
        runCurrent()
        state(PlayerStatus.Loading)
        runCurrent()
        state(PlayerStatus.Error, positionMs = 1_000, decodeFailure = true)
        runCurrent()
        assertEquals(1, resolver.choices.size)
        assertEquals("Playback failed: DECODING_FAILED", m.ui.value.error)
        m.dispose()
    }

    @Test
    fun anotherKindOfErrorIsShownAtOnce() = runTest {
        val resolver = Recorder().also { it.starts(direct, transcoded) }
        val m = model(resolver)
        runCurrent()
        state(PlayerStatus.Error, positionMs = 1_000, decodeFailure = false)
        runCurrent()
        assertTrue(resolver.choices.isEmpty())
        assertEquals("Playback failed: DECODING_FAILED", m.ui.value.error)
        m.dispose()
    }

    @Test
    fun aTranscodeThatCannotBeDecodedIsNotRetried() = runTest {
        val resolver = Recorder().also { it.starts(transcoded, transcoded) }
        val m = model(resolver)
        runCurrent()
        state(PlayerStatus.Error, decodeFailure = true)
        runCurrent()
        assertTrue(resolver.choices.isEmpty())
        assertEquals("Playback failed: DECODING_FAILED", m.ui.value.error)
        m.dispose()
    }

    @Test
    fun whenTheServerCannotSwitchTheErrorIsShown() = runTest {
        val resolver = Recorder().also { it.first = direct; it.onChoice = { throw ApiException.Network(java.io.IOException("down")) } }
        val m = model(resolver)
        runCurrent()
        state(PlayerStatus.Error, positionMs = 3_000, decodeFailure = true)
        runCurrent()
        assertTrue(m.ui.value.error != null)
        m.dispose()
    }

    @Test
    fun aTranscodeOffersEveryAudioStreamOfTheFileAndMarksTheOneItPlays() = runTest {
        val resolver = Recorder().also { it.starts(transcoded, transcoded) }
        val m = model(resolver)
        runCurrent()
        val choices = m.ui.value.audioChoices!!
        assertEquals(listOf(1, 2), choices.map { it.id }) // a stream's index is its id
        assertEquals(listOf(false, true), choices.map { it.selected })
        assertEquals(listOf("English - Dolby Digital+ - 5.1", "Hungarian - AAC - Stereo - Default"), choices.map { it.label })
        m.dispose()
    }

    @Test
    fun aDirectPlayLeavesTheAudioMenuToThePlayer() = runTest {
        val resolver = Recorder().also { it.starts(direct, direct) }
        val m = model(resolver)
        runCurrent()
        assertNull(m.ui.value.audioChoices)
        m.dispose()
    }

    @Test
    fun anotherAudioTrackOfATranscodeIsAskedForAtTheSamePosition() = runTest {
        val english = transcoded.copy(playSessionId = "ps-en", audioStreamIndex = 1, source = PlaybackSource.Remote("http://h/master-en.m3u8"))
        val resolver = Recorder().also { it.first = transcoded; it.onChoice = { english } }
        val m = model(resolver)
        runCurrent()
        state(PlayerStatus.Playing, positionMs = 30_000)
        runCurrent()
        m.selectAudio(1)
        runCurrent()
        assertEquals(listOf(PlaybackChoice(audioStreamIndex = 1)), resolver.choices)
        assertEquals(Triple(english.source, english.subtitles, 30_000L), fake.opened)
        assertEquals(listOf(true, false), m.ui.value.audioChoices!!.map { it.selected })
        assertTrue(fake.calls.none { it.startsWith("audio=") }, "the player is not told to switch itself")
        assertEquals(listOf("begin Transcode ps-hls at=5000", "end 30000", "begin Transcode ps-en at=30000"), events)
        m.dispose()
    }

    @Test
    fun aDirectPlaySwitchesAudioInThePlayer() = runTest {
        val resolver = Recorder().also { it.starts(direct, direct) }
        val m = model(resolver)
        runCurrent()
        m.selectAudio(2)
        assertTrue("audio=2" in fake.calls)
        assertTrue(resolver.choices.isEmpty())
        m.dispose()
    }
}
