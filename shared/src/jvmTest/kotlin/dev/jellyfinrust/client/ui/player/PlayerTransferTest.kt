package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackChoice
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.RemoteCommand
import dev.jellyfinrust.client.playback.RemotePlayback
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.playback.SubtitlePrefs
import dev.jellyfinrust.client.playback.TakenOver
import dev.jellyfinrust.client.playback.TakenOverBy
import dev.jellyfinrust.client.playback.Track
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.movie
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A playback that moves between devices: the player that takes it over, and the one that gives it away. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerTransferTest {
    private val fake = FakeVideoPlayer()
    private val reports = mutableListOf<String>()
    private val reporter = object : PlaybackReporting {
        private var tracks = ""
        override fun tracks(audio: Int?, subtitle: Int?) { tracks = "audio=$audio subtitle=$subtitle" }
        override fun begin(item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long, playMethod: PlayMethod, playSessionId: String?) {
            reports += "begin ${item.id} $startPositionMs $tracks"
        }
        override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) { reports += "progress $positionMs paused=$paused $tracks" }
        override fun end(positionMs: Long, durationMs: Long, ended: Boolean) { reports += "end $positionMs $tracks" }
    }

    // Two audio tracks, the first the default, and two subtitles, of which the preferences ask for the first.
    private val streams = listOf(
        MediaStream(0, "Video", "h264"),
        MediaStream(1, "Audio", "aac", "eng", isDefault = true), MediaStream(2, "Audio", "aac", "hun"),
        MediaStream(3, "Subtitle", "subrip", "eng"), MediaStream(4, "Subtitle", "subrip", "hun"),
    )
    private val audioTracks = listOf(Track(1, null, "eng", "aac", true, false), Track(2, null, "hun", "aac", false, false))
    private val subtitleTracks = listOf(Track(1, null, "eng", "subrip", false, false), Track(2, null, "hun", "subrip", false, false))
    private val asked = mutableListOf<Pair<String, PlaybackChoice?>>()
    private var method = PlayMethod.DirectPlay
    private val resolver = object : PlaybackResolver {
        fun answer(id: String, audio: Int? = null, offset: Long = 0) = ResolvedPlayback(
            movie(id, runtime = 1_000_0000 * 600), PlaybackSource.Remote("http://h/$id"), emptyList(), startPositionMs = 5_000, mediaSourceId = "ms1", streams = streams,
            subtitlePrefs = SubtitlePrefs("eng", "Always"), playMethod = method, audioStreamIndex = audio, streamOffsetMs = offset,
        )
        override suspend fun resolve(itemId: String): ResolvedPlayback { asked += itemId to null; return answer(itemId) }
        override suspend fun resolveWith(itemId: String, choice: PlaybackChoice): ResolvedPlayback {
            asked += itemId to choice
            return if (method == PlayMethod.Transcode) answer(itemId, choice.audioStreamIndex, choice.startPositionMs ?: 0) else answer(itemId)
        }
    }
    private val commands = MutableSharedFlow<RemoteCommand>()
    private var left = 0
    private val taken = mutableListOf<TakenOver>()

    private fun from(audio: Int? = 2, subtitle: Int? = 4, source: String? = "ms1", id: String = "m1") =
        RemotePlayback("s1", "tv", "TV", movie(id), 42_000, paused = true, audioStreamIndex = audio, subtitleStreamIndex = subtitle, mediaSourceId = source, reportedAt = "t")

    private var afterStop: suspend () -> Unit = {}

    private fun TestScope.model(createPlayer: () -> VideoPlayer? = { fake }, takeOver: (suspend () -> RemotePlayback?)? = null): PlayerModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return PlayerModel(
            "m1", resolver, createPlayer, reporter, context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job]), io = dispatcher,
            afterStop = { afterStop() }, leave = { left++ }, takeOver = takeOver, commands = commands, onTakenOver = { taken += it },
        )
    }

    private fun TestScope.play(status: PlayerStatus, positionMs: Long, audio: List<Track> = audioTracks, subtitles: List<Track> = subtitleTracks) {
        fake.state.value = PlayerState(status, positionMs, 600_000, audioTracks = audio, subtitleTracks = subtitles)
        runCurrent()
    }

    @Test
    fun continuesAtTheOtherDevicesPositionWithItsTracks() = runTest {
        val m = model { from() }
        runCurrent()
        assertEquals(42_000, fake.opened?.third)
        assertEquals(listOf("begin m1 42000 audio=2 subtitle=4"), reports)
        play(PlayerStatus.Playing, 42_000)
        assertTrue("audio=2" in fake.calls && "subtitle=2" in fake.calls, fake.calls.toString())
        m.dispose()
    }

    @Test
    fun subtitlesThatWereOffStayOff() = runTest {
        val m = model { from(audio = 1, subtitle = -1) }
        runCurrent()
        play(PlayerStatus.Playing, 42_000)
        assertFalse(fake.calls.any { it.startsWith("audio=") || it.startsWith("subtitle=") }, fake.calls.toString())
        m.dispose()
    }

    @Test
    fun tracksTheOtherDeviceDidNotNameArePickedAsEver() = runTest {
        val m = model { from(audio = null, subtitle = null) }
        runCurrent()
        assertEquals(42_000, fake.opened?.third)
        play(PlayerStatus.Playing, 42_000)
        assertTrue("subtitle=1" in fake.calls, fake.calls.toString()) // the preferences'
        assertFalse(fake.calls.any { it.startsWith("audio=") })
        m.dispose()
    }

    @Test
    fun theTracksOfAnotherVersionOfTheItemMeanNothingHere() = runTest {
        val m = model { from(source = "ms2") }
        runCurrent()
        play(PlayerStatus.Playing, 42_000)
        assertEquals(42_000, fake.opened?.third)
        assertTrue("subtitle=1" in fake.calls && "audio=2" !in fake.calls, fake.calls.toString())
        m.dispose()
    }

    @Test
    fun aTranscodeIsAskedForAtThePositionWithTheTracks() = runTest {
        method = PlayMethod.Transcode
        val m = model { from() }
        runCurrent()
        val choice = asked.single().second!!
        assertEquals(PlaybackChoice(audioStreamIndex = 2, startPositionMs = 42_000, subtitleStreamIndex = 4, keepSubtitle = true, tracksOf = "ms1"), choice)
        assertEquals(0, fake.opened?.third) // the stream starts there
        assertEquals("begin m1 42000 audio=2 subtitle=4", reports.single())
        m.dispose()
    }

    @Test
    fun theTracksStayWhenTheDeviceCannotDecodeTheFileAndPlaysATranscode() = runTest {
        for ((subtitle, wanted) in listOf(4 to 4, -1 to null)) for (tracksKnown in listOf(false, true)) {
            asked.clear()
            method = PlayMethod.DirectPlay
            val m = model { from(subtitle = subtitle) }
            runCurrent()
            method = PlayMethod.Transcode
            // It fails before it knew any tracks, or before it has switched to the ones it was asked for.
            if (tracksKnown) play(PlayerStatus.Loading, 0)
            fake.state.value = fake.state.value.copy(status = PlayerStatus.Error, error = "no decoder", decodeFailure = true)
            runCurrent()
            val choice = asked.last().second!!
            assertTrue(choice.afterDecodeFailure)
            assertEquals(42_000, choice.startPositionMs)
            assertEquals(2, choice.audioStreamIndex)
            assertEquals(true to wanted, choice.keepSubtitle to choice.subtitleStreamIndex)
            m.dispose()
            fake.state.value = PlayerState()
        }
    }

    @Test
    fun whatTheOtherDevicePlaysByNowIsPlayed() = runTest {
        val m = model { from(id = "m2") }
        runCurrent()
        assertEquals("m2", asked.single().first)
        assertEquals("Movie m2", m.ui.value.title)
        m.dispose()
    }

    @Test
    fun aPlaybackThatIsOverStartsWhereTheServerSays() = runTest {
        val m = model { null }
        runCurrent()
        assertEquals(listOf<Pair<String, PlaybackChoice?>>("m1" to null), asked)
        assertEquals(5_000, fake.opened?.third)
        m.dispose()
    }

    @Test
    fun aDeviceThatCannotPlayDoesNotStopTheOther() = runTest {
        var taken = 0
        val m = model(createPlayer = { null }) { taken++; from() }
        runCurrent()
        assertEquals(PlayerModel.UNSUPPORTED, m.ui.value.error)
        m.dispose()
        val broken = model(createPlayer = { error("no libmpv") }) { taken++; from() }
        runCurrent()
        assertEquals("no libmpv", broken.ui.value.error)
        broken.dispose()
        assertEquals(0, taken)
    }

    private suspend fun TestScope.command(command: RemoteCommand) {
        commands.emit(command)
        runCurrent()
    }

    @Test
    fun aPauseFromAnotherDeviceIsAnsweredWithWhereItIsAndTheTracks() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, 30_000)
        play(PlayerStatus.Playing, 37_500, audio = audioTracks.map { it.copy(selected = it.id == 2) }, subtitles = subtitleTracks.map { it.copy(selected = it.id == 1) })
        reports.clear()
        command(RemoteCommand.Pause)
        assertEquals("pause=true", fake.calls.last())
        assertEquals(listOf("progress 37500 paused=true audio=2 subtitle=3"), reports) // at once, not at the next ten seconds
        m.dispose()
    }

    @Test
    fun aPausedPlayerAnswersAPauseToo() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, 30_000)
        play(PlayerStatus.Paused, 30_000)
        play(PlayerStatus.Paused, 55_000) // the user looked for another place
        reports.clear()
        command(RemoteCommand.Pause)
        assertEquals(listOf("progress 55000 paused=true audio=1 subtitle=-1"), reports)
        m.dispose()
    }

    @Test
    fun aStopFromAnotherDeviceEndsPlaybackAndLeavesThePlayer() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, 30_000)
        reports.clear()
        val sent = CompletableDeferred<Unit>()
        afterStop = { sent.await() }
        command(RemoteCommand.Stop)
        assertEquals("stop", fake.calls.last())
        assertTrue(reports.single().startsWith("end 30000"), reports.toString())
        assertEquals(0, left) // the player is released with the screen, and keeps iOS from suspending the app before the report is sent
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, left)
        m.dispose()
        assertEquals(1, reports.size) // and nothing after it
    }

    @Test
    fun aTakeoverIsAStopThatSaysWhoGoesOn() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, 30_000)
        m.setLocked(true)
        val by = TakenOverBy("TV", "Web")
        command(RemoteCommand.TakenOver(by))
        command(RemoteCommand.TakenOver(TakenOverBy("Other"))) // it is over already
        assertEquals(listOf(TakenOver("Movie m1", by)), taken)
        assertTrue(reports.last().startsWith("end 30000"), reports.toString())
        assertEquals(1, left)
        m.dispose()
    }

    @Test
    fun aPlainStopSaysNothing() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, 30_000)
        command(RemoteCommand.Stop)
        assertEquals(1, left)
        assertEquals(emptyList(), taken)
        m.dispose()
    }

    @Test
    fun aStopDuringARestartOfTheStreamStartsNothingMore() = runTest {
        method = PlayMethod.Transcode
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, 30_000)
        m.seekTo(500_000) // beyond what was sent: the stream is asked for again, after a moment
        afterStop = { awaitCancellation() } // the stop report is slow
        command(RemoteCommand.Stop)
        fake.calls.clear()
        advanceTimeBy(5_000)
        assertFalse("open" in fake.calls, fake.calls.toString())
        m.dispose()
    }

    @Test
    fun theOtherCommandsAreTheButtons() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, 30_000)
        play(PlayerStatus.Paused, 30_000)
        command(RemoteCommand.Play)
        assertEquals("pause=false", fake.calls.last())
        command(RemoteCommand.SeekTo(50_000))
        assertEquals("seekTo=50000", fake.calls.last())
        m.dispose()
    }
}
