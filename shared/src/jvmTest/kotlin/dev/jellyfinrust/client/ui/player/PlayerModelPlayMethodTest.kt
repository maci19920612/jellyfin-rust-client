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
import kotlinx.coroutines.CompletableDeferred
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
    private var fake = FakeVideoPlayer(losesSideloadedCuesOnSeek = true) // Media3's habit, as on the tablet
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
        var onChoice: suspend (PlaybackChoice) -> ResolvedPlayback = { error("no answer") }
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

    /** Lets a seek's debounce (and what it starts) run. */
    private fun TestScope.settle() {
        testScheduler.advanceTimeBy(500)
        runCurrent()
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

        assertEquals(listOf(PlaybackChoice(afterDecodeFailure = true, startPositionMs = 42_000)), resolver.choices)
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
        assertEquals(listOf(PlaybackChoice(audioStreamIndex = 1, startPositionMs = 30_000)), resolver.choices)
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

    // --- A transcode's timeline starts where it was asked to start; the screen sees the file's own.

    private val runtime = movie("m1", "Test Movie", runtime = 6_000_000_000) // 10 minutes
    private val resumedTranscode = transcoded.copy(item = runtime, streamOffsetMs = 100_000, startPositionMs = 100_000)

    private fun rawState(positionMs: Long, durationMs: Long) {
        fake.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = positionMs, durationMs = durationMs)
    }

    @Test
    fun aTranscodeOpensAtItsOwnZeroAndShowsTheFilesPositionAndLength() = runTest {
        val resolver = Recorder().also { it.starts(resumedTranscode, resumedTranscode) }
        val m = model(resolver)
        runCurrent()
        assertEquals(0L, fake.opened?.third)
        rawState(positionMs = 5_000, durationMs = 40_000)
        runCurrent()
        assertEquals(105_000L, m.ui.value.player.positionMs)
        assertEquals(600_000L, m.ui.value.player.durationMs) // the file's, not the part transcoded so far
        assertEquals("begin Transcode ps-hls at=100000", events.single())
        m.dispose()
    }

    @Test
    fun aSeekInsideWhatTheServerHasSentIsMadeByThePlayer() = runTest {
        val resolver = Recorder().also { it.starts(resumedTranscode, resumedTranscode) }
        val m = model(resolver)
        runCurrent()
        rawState(positionMs = 5_000, durationMs = 40_000)
        runCurrent()
        m.seekTo(120_000) // 20 s into the transcode, which has 40 s
        assertTrue("seekTo=20000" in fake.calls)
        assertTrue(resolver.choices.isEmpty())
        m.seekBy(10_000) // from 120 s, though the player still says 105 s
        assertTrue("seekTo=30000" in fake.calls, fake.calls.toString())
        assertEquals(130_000, m.ui.value.player.positionMs)
        rawState(positionMs = 30_100, durationMs = 40_000)
        runCurrent()
        assertEquals(130_100, m.ui.value.player.positionMs)
        m.dispose()
    }

    @Test
    fun choosingATrackRightAfterASeekKeepsTheSeek() = runTest {
        for (choose in listOf<(PlayerModel) -> Unit>({ it.selectAudio(1) }, { it.selectSubtitle(-4) })) {
            fake = FakeVideoPlayer()
            val resolver = Recorder().also { it.starts(resumedTranscode, resumedTranscode) }
            val m = model(resolver)
            runCurrent()
            rawState(positionMs = 5_000, durationMs = 40_000)
            runCurrent()
            m.seekTo(120_000)
            choose(m)
            runCurrent()
            assertEquals(120_000, resolver.choices.single().startPositionMs)
            m.dispose()
        }
    }

    @Test
    fun aSeekBeyondItOrBeforeItsStartAsksTheServerToStartThere() = runTest {
        val later = resumedTranscode.copy(streamOffsetMs = 300_000, startPositionMs = 300_000, playSessionId = "ps-later")
        val resolver = Recorder().also { it.first = resumedTranscode; it.onChoice = { later } }
        val m = model(resolver)
        runCurrent()
        rawState(positionMs = 5_000, durationMs = 40_000)
        runCurrent()
        m.seekTo(300_000)
        settle()
        assertEquals(listOf(PlaybackChoice(startPositionMs = 300_000, audioStreamIndex = 2)), resolver.choices) // the audio in use stays
        assertEquals(0L, fake.opened?.third)
        assertEquals(listOf("begin Transcode ps-hls at=100000", "end 105000", "begin Transcode ps-later at=300000"), events)
        // Before where this transcode starts is beyond it as well.
        resolver.choices.clear()
        rawState(positionMs = 5_000, durationMs = 40_000)
        runCurrent()
        m.seekTo(50_000)
        settle()
        assertEquals(listOf(PlaybackChoice(startPositionMs = 50_000, audioStreamIndex = 2)), resolver.choices)
        m.dispose()
    }

    @Test
    fun aSeekThatRestartsTheStreamShowsItsTargetAndTheFilesLengthThroughout() = runTest {
        val film = movie("m1", "Test Movie").copy(runTimeTicks = 6_000_000_000) // 10 minutes
        val now = resumedTranscode.copy(item = film)
        val later = now.copy(streamOffsetMs = 300_000, startPositionMs = 300_000)
        val resolver = Recorder().also { it.first = now; it.onChoice = { later } }
        val m = model(resolver)
        fun shown() = m.ui.value.player.run { positionMs to durationMs }
        runCurrent()
        rawState(positionMs = 5_000, durationMs = 40_000)
        runCurrent()
        m.seekTo(300_000)
        assertEquals(300_000L to 600_000L, shown())
        fake.state.value = PlayerState(status = PlayerStatus.Idle, positionMs = 5_000, durationMs = 0) // stopped
        runCurrent()
        assertEquals(300_000L to 600_000L, shown())
        settle()
        fake.state.value = PlayerState(status = PlayerStatus.Loading, positionMs = 0, durationMs = 0)
        runCurrent()
        assertEquals(300_000L to 600_000L, shown())
        rawState(positionMs = 1_000, durationMs = 40_000)
        runCurrent()
        assertEquals(301_000L to 600_000L, shown())
        m.dispose()
    }

    @Test
    fun theFallbackAndAnAudioSwitchStartWhereThePlaybackIs() = runTest {
        val resolver = Recorder().also { it.first = resumedTranscode; it.onChoice = { resumedTranscode } }
        val m = model(resolver)
        runCurrent()
        rawState(positionMs = 20_000, durationMs = 60_000) // 120 s in the file
        runCurrent()
        m.selectAudio(1)
        runCurrent()
        assertEquals(listOf(PlaybackChoice(audioStreamIndex = 1, startPositionMs = 120_000)), resolver.choices)
        m.dispose()
    }

    @Test
    fun restartAsksForTheStartOfAResumedTranscode() = runTest {
        val resolver = Recorder().also { it.first = resumedTranscode; it.onChoice = { resumedTranscode.copy(streamOffsetMs = 0, startPositionMs = 0) } }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val m = PlayerModel("m1", resolver, { fake }, reporter, context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job]), io = dispatcher, restart = true)
        runCurrent()
        assertEquals(listOf(PlaybackChoice(startPositionMs = 0)), resolver.choices)
        assertEquals(0L, fake.opened?.third)
        m.dispose()
    }

    @Test
    fun theSubtitleTheUserHasOnStaysOnWhenTheStreamRestarts() = runTest {
        val withSubs = resumedTranscode.copy(
            streams = streams + MediaStream(3, "Subtitle", "subrip", "eng", isExternal = true),
            subtitles = listOf(dev.jellyfinrust.client.playback.ExternalSubtitle("http://h/s3.vtt", null, "eng", 3)),
        )
        val resolver = Recorder().also { it.first = withSubs; it.onChoice = { withSubs } }
        val m = model(resolver)
        runCurrent()
        fake.state.value = PlayerState(
            status = PlayerStatus.Playing, positionMs = 5_000, durationMs = 40_000,
            subtitleTracks = listOf(dev.jellyfinrust.client.playback.Track(1, null, "eng", "subrip", selected = true, external = true, streamIndex = 3)),
        )
        runCurrent()
        m.seekTo(400_000)
        settle()
        // The tracks of the new stream arrive with the subtitle off, as the player opens them.
        fake.calls.clear()
        fake.state.value = PlayerState(
            status = PlayerStatus.Playing, positionMs = 0, durationMs = 40_000,
            subtitleTracks = listOf(dev.jellyfinrust.client.playback.Track(1, null, "eng", "subrip", selected = false, external = true, streamIndex = 3)),
        )
        runCurrent()
        assertTrue("subtitle=1" in fake.calls, fake.calls.toString())
        m.dispose()
    }

    private val player2 = dev.jellyfinrust.client.playback.Track(2, null, "hun", "aac", selected = true, external = false)

    @Test
    fun theSeekEdgeIsThreeSecondsBeforeTheEndOfWhatWasSent() = runTest {
        val resolver = Recorder().also { it.first = resumedTranscode; it.onChoice = { resumedTranscode } }
        val m = model(resolver)
        runCurrent()
        rawState(positionMs = 5_000, durationMs = 40_000) // 40 s sent, from 100 s
        runCurrent()
        m.seekTo(136_000) // 36 s in: 4 s before the edge
        assertTrue("seekTo=36000" in fake.calls)
        assertTrue(resolver.choices.isEmpty())
        m.seekTo(137_000) // 37 s: within 3 s of the edge
        settle()
        assertEquals(1, resolver.choices.size)
        m.dispose()
    }

    @Test
    fun aTranscodeNeverTellsThePlayerToSwitchItsOneAudioTrack() = runTest {
        val resolver = Recorder().also { it.starts(transcoded, transcoded) }
        val m = model(resolver)
        runCurrent()
        fake.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 1_000, durationMs = 60_000, audioTracks = listOf(player2.copy(id = 1, selected = false), player2))
        runCurrent()
        assertTrue(fake.calls.none { it.startsWith("audio=") }, fake.calls.toString())
        m.dispose()
    }

    @Test
    fun theAudioAlreadyPlayingIsNotAskedForAgain() = runTest {
        val resolver = Recorder().also { it.starts(transcoded, transcoded) }
        val m = model(resolver)
        runCurrent()
        m.selectAudio(2)
        runCurrent()
        assertTrue(resolver.choices.isEmpty())
        assertTrue(fake.calls.none { it.startsWith("audio=") })
        m.dispose()
    }

    @Test
    fun aFileFromTheDeviceItselfIsNeverSwitchedToTheServer() = runTest {
        val local = direct.copy(source = PlaybackSource.Local("/data/m1.mkv"))
        val resolver = Recorder().also { it.starts(local, transcoded) }
        val m = model(resolver)
        runCurrent()
        state(PlayerStatus.Error, decodeFailure = true)
        runCurrent()
        assertTrue(resolver.choices.isEmpty())
        assertEquals("Playback failed: DECODING_FAILED", m.ui.value.error)
        m.dispose()
    }

    @Test
    fun aSleepingPlayerIsNotSwitchedEither() = runTest {
        val resolver = Recorder().also { it.starts(direct, transcoded) }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val m = PlayerModel(
            "m1", resolver, { fake }, reporter, context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job]), io = dispatcher,
            sleepClock = { testScheduler.currentTime }, sleepMinuteMs = 1_000,
        )
        runCurrent()
        m.setSleepTimer(1)
        testScheduler.advanceTimeBy(1_500)
        runCurrent()
        state(PlayerStatus.Error, decodeFailure = true)
        runCurrent()
        assertTrue(resolver.choices.isEmpty())
        m.dispose()
    }

    @Test
    fun theFallbackIsTriedOnceEvenWhenTheServerStillOffersTheOriginal() = runTest {
        // A server that answers the retry with direct play again would loop forever without the guard.
        val resolver = Recorder().also { it.starts(direct, direct) }
        val m = model(resolver)
        runCurrent()
        state(PlayerStatus.Error, positionMs = 2_000, decodeFailure = true)
        runCurrent()
        assertEquals(1, resolver.choices.size)
        state(PlayerStatus.Loading)
        runCurrent()
        state(PlayerStatus.Error, positionMs = 2_000, decodeFailure = true)
        runCurrent()
        assertEquals(1, resolver.choices.size)
        assertEquals("Playback failed: DECODING_FAILED", m.ui.value.error)
        m.dispose()
    }

    @Test
    fun replayingAResumedTranscodeAtItsEndStartsTheFileOver() = runTest {
        val resolver = Recorder().also { it.first = resumedTranscode; it.onChoice = { resumedTranscode.copy(streamOffsetMs = 0, startPositionMs = 0) } }
        val m = model(resolver)
        runCurrent()
        fake.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 500_000, durationMs = 500_000)
        runCurrent()
        m.togglePause()
        settle()
        assertEquals(listOf(PlaybackChoice(startPositionMs = 0, audioStreamIndex = 2)), resolver.choices.takeLast(1))
        m.dispose()
    }

    @Test
    fun theSubtitleInUseSurvivesTheFallbackWhenTheTracksAreKnown() = runTest {
        val withSub = direct.copy(streams = streams + MediaStream(3, "Subtitle", "subrip", "eng"))
        val resolver = Recorder().also { it.first = withSub; it.onChoice = { transcoded } }
        val m = model(resolver)
        runCurrent()
        fake.state.value = PlayerState(
            status = PlayerStatus.Playing, positionMs = 9_000, durationMs = 60_000,
            subtitleTracks = listOf(dev.jellyfinrust.client.playback.Track(1, null, "eng", "subrip", selected = true, external = false)),
        )
        runCurrent()
        state(PlayerStatus.Error, positionMs = 9_500, decodeFailure = true)
        runCurrent()
        assertEquals(
            listOf(PlaybackChoice(afterDecodeFailure = true, startPositionMs = 9_000, keepSubtitle = true, subtitleStreamIndex = 3)),
            resolver.choices,
        )
        m.dispose()
    }

    @Test
    fun withTheTracksUnknownTheFallbackLeavesTheSubtitleToThePreferences() = runTest {
        val resolver = Recorder().also { it.starts(direct, transcoded) }
        val m = model(resolver)
        runCurrent()
        state(PlayerStatus.Error, decodeFailure = true) // failed before the player listed any track
        runCurrent()
        assertEquals(false, resolver.choices.single().keepSubtitle)
        m.dispose()
    }

    @Test
    fun anUnloadedEmbeddedSubtitleIsOfferedAndPickingItRestartsTheStreamWithIt() = runTest {
        val embedded = MediaStream(3, "Subtitle", "subrip", "eng", "English")
        val picks = transcoded.copy(unloadedSubtitles = listOf(embedded))
        val resolver = Recorder().also { it.first = picks; it.onChoice = { picks.copy(unloadedSubtitles = emptyList()) } }
        val m = model(resolver)
        runCurrent()
        assertEquals(listOf(-4), m.ui.value.unloadedSubtitles.map { it.id })
        rawState(positionMs = 30_000, durationMs = 90_000)
        runCurrent()
        m.selectSubtitle(-4)
        runCurrent()
        assertEquals(
            listOf(PlaybackChoice(audioStreamIndex = 2, subtitleStreamIndex = 3, keepSubtitle = true, startPositionMs = 30_000)),
            resolver.choices,
        )
        assertTrue(m.ui.value.unloadedSubtitles.isEmpty())
        m.dispose()
    }

    @Test
    fun goingToAnotherEpisodeOfATranscodeStartsItAtTheStartNotAtItsResumePoint() = runTest {
        val e1 = dev.jellyfinrust.client.testing.episode("e1", number = 1)
        val e2 = dev.jellyfinrust.client.testing.episode("e2", number = 2)
        val first = transcoded.copy(item = e1)
        val resolver = Recorder().also { it.first = first; it.onChoice = { first.copy(item = e2, startPositionMs = 0) } }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val m = PlayerModel(
            "e1", resolver, { fake }, reporter, context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job]), io = dispatcher,
            episodes = { _, _ -> listOf(e1, e2) },
        )
        runCurrent()
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        assertEquals(listOf(PlaybackChoice(startPositionMs = 0)), resolver.choices)
        assertEquals(0L, fake.opened?.third)
        m.dispose()
    }

    @Test
    fun aSeekWithASubtitleOnRestartsTheStreamBecauseThePlayerLosesTheCueAfterASeek() = runTest {
        // Media3 drops a side-loaded subtitle's cue after a seek inside the stream (seen on the tablet): a fresh stream shows it.
        val withSub = resumedTranscode.copy(
            streams = streams + MediaStream(3, "Subtitle", "subrip", "eng", isExternal = true),
            subtitles = listOf(dev.jellyfinrust.client.playback.ExternalSubtitle("http://h/s3.vtt", null, "eng", 3)),
        )
        val resolver = Recorder().also { it.first = withSub; it.onChoice = { withSub } }
        val m = model(resolver)
        runCurrent()
        fake.state.value = PlayerState(
            status = PlayerStatus.Playing, positionMs = 5_000, durationMs = 90_000,
            subtitleTracks = listOf(dev.jellyfinrust.client.playback.Track(1, null, "eng", "subrip", selected = true, external = true, streamIndex = 3)),
        )
        runCurrent()
        m.seekTo(130_000) // well inside the 90 s sent
        settle()
        assertEquals(listOf(PlaybackChoice(startPositionMs = 130_000, audioStreamIndex = 2, keepSubtitle = true, subtitleStreamIndex = 3)), resolver.choices)
        assertTrue(fake.calls.none { it.startsWith("seekTo") })
        m.dispose()
    }

    @Test
    fun aRestartThatFailsToDecodeAtOnceFallsBackToWhereItOpenedNotToTheResumePoint() = runTest {
        val resumed300 = direct.copy(startPositionMs = 300_000)
        val resolver = Recorder().also { it.onChoice = { c -> if (c.afterDecodeFailure) transcoded.copy(startPositionMs = 300_000) else resumed300 } }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val m = PlayerModel("m1", resolver, { fake }, reporter, context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job]), io = dispatcher, restart = true)
        runCurrent()
        assertEquals(0L, fake.opened?.third) // restarted from 0
        state(PlayerStatus.Error, decodeFailure = true) // before anything loaded
        runCurrent()
        assertEquals(PlaybackChoice(afterDecodeFailure = true, startPositionMs = 0), resolver.choices.last())
        assertEquals(0L, fake.opened?.third)
        m.dispose()
    }

    private val withSub = resumedTranscode.copy(
        streams = streams + MediaStream(3, "Subtitle", "subrip", "eng", isExternal = true),
        subtitles = listOf(dev.jellyfinrust.client.playback.ExternalSubtitle("http://h/s3.vtt", null, "eng", 3)),
    )

    private fun subtitleOn() {
        fake.state.value = PlayerState(
            status = PlayerStatus.Playing, positionMs = 5_000, durationMs = 90_000,
            subtitleTracks = listOf(dev.jellyfinrust.client.playback.Track(1, null, "eng", "subrip", selected = true, external = true, streamIndex = 3)),
        )
    }

    @Test
    fun twoQuickSeeksWhileTheStreamRestartsMakeOneRestartAtTheSumOfBoth() = runTest {
        val gate = CompletableDeferred<Unit>()
        val resolver = Recorder().also { it.first = withSub; it.onChoice = { gate.await(); withSub.copy(streamOffsetMs = 165_000) } }
        val m = model(resolver)
        runCurrent()
        subtitleOn()
        runCurrent() // 105 s in the file
        m.seekBy(30_000)
        m.seekBy(30_000)
        runCurrent()
        gate.complete(Unit)
        testScheduler.advanceTimeBy(2_000)
        runCurrent()
        assertEquals(1, resolver.choices.size, resolver.choices.toString())
        // The retargeted restart keeps what the first one carried: the audio and the subtitle in use.
        assertEquals(PlaybackChoice(startPositionMs = 165_000, audioStreamIndex = 2, keepSubtitle = true, subtitleStreamIndex = 3), resolver.choices.single())
        // Nothing was sent to the stopped player meanwhile.
        assertTrue(fake.calls.none { it.startsWith("seek") }, fake.calls.toString())
        m.dispose()
    }

    @Test
    fun aSeekMadeWhileTheStreamRestartsMovesTheRestartAndDoesNotStartAnother() = runTest {
        val gate = CompletableDeferred<Unit>()
        val resolver = Recorder().also { it.first = withSub; it.onChoice = { c -> gate.await(); withSub.copy(streamOffsetMs = c.startPositionMs ?: 0) } }
        val m = model(resolver)
        runCurrent()
        subtitleOn()
        runCurrent()
        m.seekTo(300_000)
        testScheduler.advanceTimeBy(1_000) // the restart is on its way (waiting for the server)
        runCurrent()
        m.seekTo(400_000)
        gate.complete(Unit)
        testScheduler.advanceTimeBy(2_000)
        runCurrent()
        assertEquals(0L, fake.opened?.third) // opened once, at the latest target (its own 0)
        assertEquals(400_000L, resolver.choices.last().startPositionMs)
        assertEquals(1, events.count { it.startsWith("begin") && it.contains("at=400000") })
        m.dispose()
    }

    @Test
    fun aHeldKeyRestartsTheStreamOnceAfterItStops() = runTest {
        val resolver = Recorder().also { it.first = withSub; it.onChoice = { withSub } }
        val m = model(resolver)
        runCurrent()
        subtitleOn()
        runCurrent()
        repeat(10) { m.seekBy(10_000); testScheduler.advanceTimeBy(30) }
        testScheduler.advanceTimeBy(2_000)
        runCurrent()
        assertEquals(1, resolver.choices.size, resolver.choices.toString())
        assertEquals(205_000L, resolver.choices.single().startPositionMs) // 105 s + 10 x 10 s
        m.dispose()
    }

    @Test
    fun aPlayerThatKeepsItsCuesSeeksInsideTheStreamWithASubtitleOn() = runTest {
        fake = FakeVideoPlayer() // mpv
        val resolver = Recorder().also { it.first = withSub; it.onChoice = { withSub } }
        val m = model(resolver)
        runCurrent()
        subtitleOn()
        runCurrent()
        m.seekTo(130_000)
        settle()
        assertTrue("seekTo=30000" in fake.calls, fake.calls.toString())
        assertTrue(resolver.choices.isEmpty())
        m.dispose()
    }

    @Test
    fun goingToAnotherEpisodeDuringAPendingRestartDoesNotCarryTheOldSubtitle() = runTest {
        val e1 = dev.jellyfinrust.client.testing.episode("e1", number = 1)
        val e2 = dev.jellyfinrust.client.testing.episode("e2", number = 2)
        val first = withSub.copy(item = e1)
        val e2Streams = listOf(
            MediaStream(0, "Video", "hevc"), MediaStream(1, "Audio", "aac", "eng", isDefault = true),
            MediaStream(5, "Subtitle", "subrip", "eng", isExternal = true),
        )
        val second = transcoded.copy(
            item = e2, streams = e2Streams, startPositionMs = 0, streamOffsetMs = 0,
            subtitles = listOf(dev.jellyfinrust.client.playback.ExternalSubtitle("http://h/s5.vtt", null, "eng", 5)),
            subtitlePrefs = dev.jellyfinrust.client.playback.SubtitlePrefs("eng", "Always"),
        )
        val resolver = Recorder().also { it.first = first; it.onChoice = { c -> if (c.startPositionMs == 0L && !c.keepSubtitle && c.audioStreamIndex == null) second else first } }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val m = PlayerModel(
            "e1", resolver, { fake }, reporter, context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job]), io = dispatcher,
            episodes = { _, _ -> listOf(e1, e2) },
        )
        runCurrent()
        subtitleOn() // e1's subtitle, stream 3, is on
        runCurrent()
        m.seekTo(400_000) // a restart is pending (debouncing)
        m.onAction(PlayerAction.NextEpisode)
        settle()
        fake.calls.clear()
        fake.state.value = PlayerState(
            status = PlayerStatus.Playing, positionMs = 1_000, durationMs = 90_000,
            subtitleTracks = listOf(dev.jellyfinrust.client.playback.Track(7, null, "eng", "subrip", selected = false, external = true, streamIndex = 5)),
        )
        runCurrent()
        assertTrue("subtitle=7" in fake.calls, fake.calls.toString()) // e2's own preferred English subtitle
        m.dispose()
    }

    @Test
    fun aSubtitleOrAudioPickedDuringAPendingRestartKeepsItsTarget() = runTest {
        val gate = CompletableDeferred<Unit>()
        val picks = withSub.copy(unloadedSubtitles = listOf(MediaStream(4, "Subtitle", "subrip", "hun", "Hungarian")))
        val resolver = Recorder().also { it.first = picks; it.onChoice = { gate.await(); picks } }
        val m = model(resolver)
        runCurrent()
        subtitleOn()
        runCurrent()
        m.seekTo(300_000)
        testScheduler.advanceTimeBy(1_000)
        runCurrent() // the restart waits for the server
        m.selectSubtitle(-5)
        assertTrue(fake.calls.none { it.startsWith("subtitle=") })
        m.selectAudio(1)
        gate.complete(Unit)
        settle()
        assertEquals(1, resolver.choices.count { it.startPositionMs == 300_000L && it.audioStreamIndex == 1 && it.subtitleStreamIndex == 4 && it.keepSubtitle }, resolver.choices.toString())
        assertTrue(resolver.choices.all { it.startPositionMs == 300_000L }, resolver.choices.toString())
        assertTrue(fake.calls.none { it.startsWith("audio=") }, fake.calls.toString())
        m.dispose()
    }

    @Test
    fun aPendingSeekByIsKeptInsideTheFile() = runTest {
        val gate = CompletableDeferred<Unit>()
        val short = withSub // 600 s
        val resolver = Recorder().also { it.first = short; it.onChoice = { gate.await(); short } }
        val m = model(resolver)
        runCurrent()
        subtitleOn()
        runCurrent()
        m.seekTo(590_000)
        m.seekBy(30_000)
        gate.complete(Unit)
        settle()
        assertEquals(600_000L, resolver.choices.single().startPositionMs)
        m.dispose()
    }

    @Test
    fun aPendingSeekByIsKeptInsideTheFilesLengthNotTheStoppedPlayersTimeline() = runTest {
        val gate = CompletableDeferred<Unit>()
        val resolver = Recorder().also { it.first = withSub; it.onChoice = { gate.await(); withSub } }
        val m = model(resolver)
        runCurrent()
        subtitleOn() // 105 s of 600 s
        runCurrent()
        fake.stopState = PlayerState(status = PlayerStatus.Idle, positionMs = 5_000, durationMs = 90_000) // Media3: the 90 s sent so far
        m.seekTo(300_000) // restart pending: the player is stopped and says so
        runCurrent()
        m.seekBy(10_000)
        gate.complete(Unit)
        settle()
        assertEquals(310_000L, resolver.choices.last().startPositionMs, resolver.choices.toString())
        m.dispose()
    }

    @Test
    fun anAudioPickDuringAFallbackRestartIsTheStreamBehindThePlayersTrackNotItsId() = runTest {
        val gate = CompletableDeferred<Unit>()
        val resolver = Recorder().also { it.first = direct; it.onChoice = { gate.await(); transcoded } }
        val m = model(resolver)
        runCurrent()
        val tracks = listOf(
            dev.jellyfinrust.client.playback.Track(0, null, "eng", "eac3", selected = false, external = false),
            dev.jellyfinrust.client.playback.Track(1, null, "hun", "aac", selected = true, external = false),
        )
        state(PlayerStatus.Playing, positionMs = 42_000, audio = tracks)
        runCurrent()
        state(PlayerStatus.Error, positionMs = 42_500, decodeFailure = true, audio = tracks)
        runCurrent() // the fallback is on its way; the menu still lists the direct play's track ids
        m.selectAudio(1) // the Hungarian track already playing: nothing to restart
        runCurrent()
        assertEquals(1, resolver.choices.size, resolver.choices.toString()) // only the fallback itself
        m.selectAudio(0) // English: its menu id is the player's track id 0, which is stream 1 (stream 0 is the video)
        m.selectAudio(7) // a track the menu never had
        gate.complete(Unit)
        settle()
        assertEquals(1, resolver.choices.last().audioStreamIndex, resolver.choices.toString())
        assertTrue(resolver.choices.none { it.audioStreamIndex == 0 || it.audioStreamIndex == 7 }, resolver.choices.toString())
        assertTrue(fake.calls.none { it.startsWith("audio=") }, fake.calls.toString())
        m.dispose()
    }
}
