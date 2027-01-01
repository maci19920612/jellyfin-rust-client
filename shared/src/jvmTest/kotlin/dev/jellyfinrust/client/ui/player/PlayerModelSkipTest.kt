package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.playback.MediaSegment
import dev.jellyfinrust.client.playback.NowPlayingStatus
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackChoice
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.RemoteCommand
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.playback.SegmentAction
import dev.jellyfinrust.client.playback.SegmentKind
import dev.jellyfinrust.client.playback.TakenOverBy
import dev.jellyfinrust.client.playback.defaultAction
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.testing.FakeMediaControls
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Skipping segments in the model, which has no screen here. What a system does to an app in the background is not seen. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerModelSkipTest {
    private val fake = FakeVideoPlayer().apply { stopState = PlayerState(status = PlayerStatus.Idle) }
    private val controls = FakeMediaControls()
    private val reports = mutableListOf<String>()
    private val reporter = object : PlaybackReporting {
        override fun begin(item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long, playMethod: PlayMethod, playSessionId: String?) {
            reports += "begin ${item.id}"
        }
        override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) = Unit
        override fun end(positionMs: Long, durationMs: Long, ended: Boolean) {
            reports += "end $positionMs of $durationMs ended=$ended"
        }
    }
    private val length = 600_000L
    private val series = listOf(episode("e1", number = 1), episode("e2", number = 2), episode("e3", number = 3)).map { it.copy(runTimeTicks = length * 10_000) }
    private val items = (series + movie("m1", runtime = length * 10_000)).associateBy { it.id }
    private val intro = MediaSegment(SegmentKind.Intro, 10_000, 40_000)
    private val credits = MediaSegment(SegmentKind.Credits, 550_000, 598_000)
    private var setting = AfterEpisode.PlayNext
    private val actions = SegmentKind.entries.associateWith(::defaultAction).toMutableMap()
    private var left = 0
    private var exits = 0
    private val asked = mutableListOf<String?>()
    private val commands = MutableSharedFlow<RemoteCommand>()

    private fun direct(id: String) = ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id")

    /** A transcode, which the server starts where it is asked to. */
    private val transcodes = object : PlaybackResolver {
        val starts = mutableListOf<Long>()
        override suspend fun resolve(itemId: String) = resolveWith(itemId, PlaybackChoice())
        override suspend fun resolveWith(itemId: String, choice: PlaybackChoice): ResolvedPlayback {
            val at = choice.startPositionMs ?: 0
            starts += at
            return direct(itemId).copy(playMethod = PlayMethod.Transcode, streamOffsetMs = at)
        }
    }

    private fun TestScope.model(
        startId: String = "e1",
        resolver: PlaybackResolver = PlaybackResolver { direct(it) },
        episodes: suspend (BaseItemDto, Boolean) -> List<BaseItemDto> = { _, _ -> series },
        segments: suspend (ResolvedPlayback) -> List<MediaSegment> = { listOf(intro, credits) },
    ): PlayerModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return PlayerModel(
            startId, resolver, { fake }, reporter, context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job]), io = dispatcher,
            episodes = episodes, sleepClock = { testScheduler.currentTime }, sleepMinuteMs = 1_000, exitApp = { exits++; true }, mediaControls = controls, leave = { left++ },
            afterEpisode = { setting }, commands = commands, segments = { asked += it.mediaSourceId; segments(it) }, segmentAction = actions::getValue,
        ).also { runCurrent() }
    }

    private fun TestScope.at(positionMs: Long, status: PlayerStatus = PlayerStatus.Playing, durationMs: Long = length) {
        fake.state.value = PlayerState(status = status, positionMs = positionMs, durationMs = durationMs)
        runCurrent()
    }

    private fun TestScope.skip(m: PlayerModel) {
        m.onAction(PlayerAction.SkipSegment)
        runCurrent()
    }

    private val PlayerModel.label get() = ui.value.skip?.label

    private fun seeks() = fake.calls.filter { it.startsWith("seekTo") }

    @Test
    fun theButtonShowsDuringTheIntroAndSkipsToItsEnd() = runTest {
        val m = model()
        assertEquals(listOf<String?>("ms-e1"), asked) // by the source that plays: another version has other times
        at(5_000)
        assertNull(m.label)
        skip(m)
        assertEquals(emptyList(), seeks()) // the key does nothing without the button
        at(10_500)
        assertEquals("Skip intro", m.label)
        skip(m)
        assertEquals(listOf("seekTo=40000"), seeks())
        assertNull(m.label) // at once: the player still says where it was
        at(11_000)
        assertNull(m.label)
        skip(m)
        assertEquals(1, seeks().size)
        at(40_000)
        assertNull(m.label)
        m.dispose()
    }

    @Test
    fun theControlsStayHiddenWhenTheButtonComesAndWhenItIsPressed() = runTest {
        val m = model()
        at(5_000)
        advanceTimeBy(4_000)
        assertFalse(m.ui.value.controlsVisible)
        at(11_000)
        assertEquals("Skip intro", m.label)
        assertFalse(m.ui.value.controlsVisible)
        skip(m)
        at(40_000)
        assertFalse(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun aLandingJustBeforeTheEndDoesNotBringTheButtonBackButASeekBackDoes() = runTest {
        val m = model()
        at(20_000)
        skip(m)
        at(38_500) // a keyframe
        assertNull(m.label)
        at(41_000)
        m.seekTo(39_000)
        at(39_000)
        assertEquals("Skip intro", m.label)
        at(41_000)
        m.seekBy(-25_000)
        at(16_000)
        assertEquals("Skip intro", m.label)
        m.dispose()
    }

    @Test
    fun aSkipThatNeverArrivesOffersTheButtonAgain() = runTest {
        val m = model()
        at(20_000)
        skip(m)
        at(20_250)
        assertNull(m.label)
        advanceTimeBy(6_000) // the connection is gone
        runCurrent()
        assertEquals("Skip intro", m.label)
        m.dispose()
    }

    @Test
    fun aPausedPlayerSkipsAndStaysPaused() = runTest {
        val m = model()
        at(19_000)
        at(20_000, PlayerStatus.Paused)
        assertEquals("Skip intro", m.label)
        skip(m)
        assertEquals(listOf("seekTo=40000"), seeks())
        assertTrue(fake.calls.none { it == "pause=false" })
        m.dispose()
    }

    @Test
    fun playbackStartsWithoutWaitingForTheSegmentsAndALateAnswerShowsTheButtonInTheMiddleOfTheIntro() = runTest {
        val answer = CompletableDeferred<List<MediaSegment>>()
        val m = model(segments = { answer.await() })
        assertEquals("open", fake.calls.last())
        at(20_000)
        assertEquals("begin e1", reports.single())
        assertNull(m.label)
        answer.complete(listOf(intro))
        runCurrent()
        assertEquals("Skip intro", m.label)
        m.dispose()
    }

    @Test
    fun anAnswerForTheEpisodeThatWasLeftIsDropped() = runTest {
        val first = CompletableDeferred<List<MediaSegment>>()
        val m = model(segments = { if (it.item.id == "e1") first.await() else emptyList() })
        at(5_000)
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        first.complete(listOf(intro))
        at(20_000)
        assertEquals(listOf<String?>("ms-e1", "ms-e2"), asked)
        assertNull(m.label)
        m.dispose()
    }

    @Test
    fun theSegmentsOfAnEpisodeAreGoneWithIt() = runTest {
        val m = model(segments = { if (it.item.id == "e1") listOf(intro) else emptyList() })
        at(20_000)
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        assertNull(m.label)
        at(20_000)
        assertNull(m.label)
        m.dispose()
    }

    @Test
    fun aServerWithoutSegmentsPlaysAsBefore() = runTest {
        val m = model(segments = { error("404") })
        at(20_000)
        assertNull(m.label)
        assertNull(m.ui.value.error)
        m.dispose()
    }

    @Test
    fun aTranscodeSeeksInsideWhatWasSentAndElseStartsAtTheEndOfTheIntro() = runTest {
        val m = model(resolver = transcodes)
        at(20_000, durationMs = 120_000) // what was sent so far
        assertEquals("Skip intro", m.label)
        skip(m)
        assertEquals(listOf("seekTo=40000"), seeks())
        at(40_000, durationMs = 120_000)
        m.seekTo(20_000)
        at(20_000, durationMs = 30_000)
        skip(m)
        assertNull(m.label)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf(0L, 40_000L), transcodes.starts)
        assertNull(m.label)
        at(0, durationMs = 30_000) // it counts from where it was started
        assertEquals(40_000, m.ui.value.player.positionMs)
        assertNull(m.label)
        assertEquals(1, asked.size) // the same file: its segments are here
        m.seekTo(15_000)
        advanceTimeBy(500)
        runCurrent()
        at(0, durationMs = 30_000)
        assertEquals("Skip intro", m.label)
        m.dispose()
    }

    @Test
    fun aPausedTranscodeThatIsStartedElsewhereStaysPaused() = runTest {
        val m = model(resolver = transcodes)
        at(19_000, durationMs = 30_000)
        at(20_000, PlayerStatus.Paused, durationMs = 30_000)
        skip(m)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf("open", "pause=true"), fake.calls.takeLast(2)) // Media3 plays whatever it opens
        m.dispose()
    }

    @Test
    fun creditsThatReachTheEndGoOnWithTheNextEpisodeAndCountAsWatched() = runTest {
        val m = model()
        at(560_000)
        assertEquals("Next episode", m.label)
        skip(m)
        assertEquals(listOf("begin e1", "end $length of $length ended=true", "begin e2"), reports)
        assertEquals(emptyList(), seeks()) // a transcode would be started for the last second
        assertEquals(2, fake.calls.count { it == "open" })
        assertEquals("pause=false", fake.calls.last { it.startsWith("pause") })
        assertEquals("ms-e2", asked.last())
        at(1_000)
        assertEquals(PlayerStatus.Playing, m.ui.value.player.status)
        at(20_000)
        assertEquals("Skip intro", m.label)
        m.dispose()
    }

    @Test
    fun withTheQuestionSkippingTheCreditsAsksIt() = runTest {
        setting = AfterEpisode.Ask
        val m = model()
        at(560_000)
        assertEquals("Skip credits", m.label)
        skip(m)
        assertEquals("e2", m.ui.value.asksForNext?.id)
        assertEquals(listOf("begin e1", "end $length of $length ended=true"), reports)
        m.playAskedFor()
        runCurrent()
        at(20_000)
        assertEquals("Skip intro", m.label)
        m.dispose()
    }

    @Test
    fun withExitAndAfterAFilmOrTheLastEpisodeThePlayerIsLeft() = runTest {
        for ((id, after) in listOf("e1" to AfterEpisode.Exit, "m1" to AfterEpisode.PlayNext, "e3" to AfterEpisode.Ask)) {
            setting = after
            left = 0
            reports.clear()
            val m = model(id)
            at(560_000)
            assertEquals("Skip credits", m.label, id)
            skip(m)
            assertEquals(1, left, id)
            assertEquals("end $length of $length ended=true", reports.last())
            m.dispose()
            runCurrent()
            assertEquals(2, reports.size, "one end is reported")
        }
    }

    @Test
    fun creditsWithASceneAfterThemSkipToTheScene() = runTest {
        val m = model(segments = { listOf(credits.copy(endMs = 590_000)) })
        at(560_000)
        assertEquals("Skip credits", m.label)
        skip(m)
        assertEquals(listOf("seekTo=590000"), seeks())
        assertEquals(1, reports.size)
        m.dispose()
    }

    @Test
    fun theButtonSaysNextEpisodeOnceThatIsKnownAndSkippingBeforeThatWaitsForIt() = runTest {
        val found = CompletableDeferred<List<BaseItemDto>>()
        val m = model(episodes = { _, _ -> found.await() })
        at(560_000)
        assertEquals("Skip credits", m.label)
        skip(m)
        assertTrue(m.ui.value.waitsForNext)
        assertEquals("pauseAtEnd", fake.calls.last()) // the credits don't play on meanwhile, and iOS lets the app wait
        at(560_200, PlayerStatus.Paused)
        assertTrue(m.ui.value.waitsForNext)
        assertEquals(PlayerStatus.Ended, m.ui.value.player.status)
        assertEquals(length, m.ui.value.player.positionMs)
        assertNull(m.label)
        assertEquals(NowPlayingStatus.Loading, controls.shown.last().status)
        found.complete(series)
        runCurrent()
        assertEquals("begin e2", reports.last())
        m.dispose()
    }

    @Test
    fun theLabelChangesWhenTheNextEpisodeIsFound() = runTest {
        val found = CompletableDeferred<List<BaseItemDto>>()
        val m = model(episodes = { _, _ -> found.await() })
        at(560_000)
        assertEquals("Skip credits", m.label)
        found.complete(series)
        runCurrent()
        assertEquals("Next episode", m.label)
        m.dispose()
    }

    @Test
    fun goingBackWhileTheNextEpisodeIsLookedUpPlaysOnFromThere() = runTest {
        val found = CompletableDeferred<List<BaseItemDto>>()
        val m = model(episodes = { _, _ -> found.await() })
        at(560_000)
        skip(m)
        m.seekBy(-100_000)
        assertFalse(m.ui.value.waitsForNext)
        assertEquals(listOf("pauseAtEnd", "pause=false", "seekTo=500000"), fake.calls.takeLast(3))
        at(500_000)
        found.complete(series)
        runCurrent()
        assertEquals(PlayerStatus.Playing, m.ui.value.player.status)
        assertEquals(listOf("begin e1", "end $length of $length ended=true", "begin e1"), reports)
        m.dispose()
    }

    @Test
    fun theSleepTimerAndAnotherDeviceStillEndThePlaybackWhileTheNextEpisodeIsWaitedFor() = runTest {
        val m = model(episodes = { _, _ -> CompletableDeferred<List<BaseItemDto>>().await() })
        m.setSleepTimer(30)
        at(560_000)
        skip(m)
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(1, exits)
        skip(m)
        assertEquals(listOf("begin e1", "end $length of $length ended=true"), reports)
        m.dispose()
        runCurrent()

        reports.clear()
        val other = model()
        at(560_000)
        commands.emit(RemoteCommand.TakenOver(TakenOverBy("TV")))
        skip(other) // it is the other device's now
        assertEquals(listOf("begin e1", "end 560000 of $length ended=false"), reports)
        assertEquals(1, left)
        other.dispose()
    }

    @Test
    fun theMediaControlsAreToldTheNewPosition() = runTest {
        val m = model()
        at(20_000)
        skip(m)
        assertEquals(40_000, controls.shown.last().positionMs)
        m.dispose()
    }

    @Test
    fun anErrorTakesTheButtonAway() = runTest {
        val m = model()
        at(20_000)
        at(20_000, PlayerStatus.Error)
        assertNull(m.label)
        m.dispose()
    }

    /** Plays at [positionMs] with the controls gone. */
    private fun TestScope.watching(m: PlayerModel, positionMs: Long, durationMs: Long = length) {
        at(positionMs, durationMs = durationMs)
        advanceTimeBy(3_100)
        runCurrent()
        assertFalse(m.ui.value.controlsVisible)
    }

    @Test
    fun theControlsStayHiddenWhileThePlayerBuffersForASkip() = runTest {
        val m = model()
        watching(m, 12_000)
        skip(m)
        at(40_000, PlayerStatus.Buffering) // Media3 does this at every seek
        assertFalse(m.ui.value.controlsVisible)
        at(40_000)
        at(40_200, PlayerStatus.Buffering) // not enough yet
        assertFalse(m.ui.value.controlsVisible)
        at(40_250)
        advanceTimeBy(1_500)
        assertFalse(m.ui.value.controlsVisible)
        at(42_000, PlayerStatus.Buffering) // this has nothing to do with the skip
        assertTrue(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun theControlsStayHiddenWhileATranscodeIsRestartedForASkip() = runTest {
        val m = model(resolver = transcodes)
        watching(m, 12_000, durationMs = 30_000)
        skip(m)
        runCurrent()
        assertFalse(m.ui.value.controlsVisible)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf(0L, 40_000L), transcodes.starts)
        at(0, PlayerStatus.Loading, durationMs = 0)
        assertFalse(m.ui.value.controlsVisible)
        at(0, PlayerStatus.Buffering, durationMs = 5_000)
        at(0, durationMs = 5_000)
        assertFalse(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun controlsThatWereThereStayForTheirTimeAfterASkip() = runTest {
        val m = model()
        at(12_000)
        assertTrue(m.ui.value.controlsVisible)
        skip(m)
        at(40_000, PlayerStatus.Buffering)
        assertTrue(m.ui.value.controlsVisible)
        at(40_000)
        assertTrue(m.ui.value.controlsVisible)
        advanceTimeBy(3_100)
        runCurrent()
        assertFalse(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun aSkipThatTakesLongOrFailsShowsTheControls() = runTest {
        val m = model()
        watching(m, 12_000)
        skip(m)
        at(40_000, PlayerStatus.Buffering)
        advanceTimeBy(9_000)
        assertFalse(m.ui.value.controlsVisible)
        advanceTimeBy(1_500)
        runCurrent()
        assertTrue(m.ui.value.controlsVisible)
        m.dispose()
        runCurrent()

        val failing = model()
        watching(failing, 12_000)
        skip(failing)
        at(40_000, PlayerStatus.Error)
        assertTrue(failing.ui.value.controlsVisible)
        failing.dispose()
    }

    @Test
    fun aPauseOrASeekOfTheUserAfterASkipShowsTheControls() = runTest {
        for (act in listOf<(PlayerModel) -> Unit>({ it.togglePause() }, { it.seekTo(200_000) })) {
            val m = model()
            watching(m, 12_000)
            skip(m)
            at(40_000, PlayerStatus.Buffering)
            act(m)
            runCurrent()
            assertTrue(m.ui.value.controlsVisible)
            m.dispose()
            runCurrent()
        }
    }

    @Test
    fun aSeekOfTheUserBeyondWhatWasSentStillShowsTheControls() = runTest {
        val m = model(resolver = transcodes)
        watching(m, 12_000, durationMs = 30_000)
        m.onAction(PlayerAction.SeekBy(100_000))
        assertTrue(m.ui.value.controlsVisible)
        at(0, PlayerStatus.Loading, durationMs = 0)
        assertTrue(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun aPausedTranscodeStaysPausedThroughASecondRestartWhileTheFirstStillLoads() = runTest {
        val m = model(resolver = transcodes)
        at(19_000, durationMs = 30_000)
        at(20_000, PlayerStatus.Paused, durationMs = 30_000)
        skip(m)
        advanceTimeBy(500)
        runCurrent()
        at(0, PlayerStatus.Loading, durationMs = 0)
        m.seekTo(300_000)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf(0L, 40_000L, 300_000L), transcodes.starts)
        assertEquals(listOf("open", "pause=true"), fake.calls.takeLast(2))

        at(0, PlayerStatus.Loading, durationMs = 0)
        at(0, PlayerStatus.Paused, durationMs = 5_000)
        m.togglePause()
        at(1_000, durationMs = 5_000)
        m.seekTo(500_000) // it plays again: the next restart does too
        advanceTimeBy(500)
        runCurrent()
        assertEquals("open", fake.calls.last())
        m.dispose()
    }

    @Test
    fun aPauseFromAnotherDeviceWhileATranscodeRestartsHolds() = runTest {
        val m = model(resolver = transcodes)
        at(20_000, durationMs = 30_000)
        skip(m)
        advanceTimeBy(500)
        runCurrent()
        at(0, PlayerStatus.Loading, durationMs = 0)
        commands.emit(RemoteCommand.Pause)
        runCurrent()
        assertEquals("pause=true", fake.calls.last())
        m.seekTo(300_000)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf("open", "pause=true"), fake.calls.takeLast(2))
        m.dispose()
    }

    @Test
    fun withoutTheFilesLengthATranscodeDoesNotEndWhereItWasSentTo() = runTest {
        val unknown = PlaybackResolver { direct(it).copy(item = series[0].copy(runTimeTicks = null), playMethod = PlayMethod.Transcode) }
        val m = model(resolver = unknown)
        at(20_000, durationMs = 42_000) // sent so far: the intro's end is near it, and nothing is over
        assertEquals("Skip intro", m.label)
        skip(m)
        advanceTimeBy(500)
        runCurrent()
        assertTrue(reports.none { "ended=true" in it }, "$reports")
        assertEquals("e1", reports.last().substringAfter("begin "))
        m.dispose()
    }

    private fun automatically(vararg kinds: SegmentKind) = kinds.forEach { actions[it] = SegmentAction.Skip }

    @Test
    fun anIntroIsSkippedOnceAndTheScreenSaysSoForAMoment() = runTest {
        automatically(SegmentKind.Intro)
        val m = model()
        at(9_900)
        assertNull(m.label)
        at(10_150)
        assertEquals(listOf("seekTo=40000"), seeks())
        assertEquals("Intro skipped", m.label)
        at(10_400) // the seek is on its way: the old position doesn't skip again
        at(38_500) // and a landing before the end neither
        at(40_000)
        assertEquals(1, seeks().size)
        assertEquals("Intro skipped", m.label)
        assertEquals(40_000, controls.shown.last().positionMs)
        advanceTimeBy(6_001)
        runCurrent()
        assertNull(m.label)
        m.dispose()
    }

    @Test
    fun undoGoesBackToWhereItWasAndTheButtonShows() = runTest {
        automatically(SegmentKind.Intro)
        val m = model()
        at(12_000) // continued in the middle of it
        at(40_000)
        m.onAction(PlayerAction.UndoSkip)
        runCurrent()
        assertEquals(listOf("seekTo=40000", "seekTo=12000"), seeks())
        assertEquals("Skip intro", m.label)
        at(12_000)
        at(13_000)
        assertEquals(2, seeks().size)
        m.onAction(PlayerAction.UndoSkip) // nothing is left to undo
        assertEquals(2, seeks().size)
        skip(m)
        assertEquals("seekTo=40000", seeks().last())
        assertNull(m.label) // the user did that
        m.dispose()
    }

    @Test
    fun seekingBackIntoASegmentShowsTheButtonAlsoWhenItWasNeverSkipped() = runTest {
        automatically(SegmentKind.Intro)
        for (back in listOf<(PlayerModel) -> Unit>({ it.seekTo(15_000) }, { it.seekBy(-285_000) })) {
            fake.calls.clear()
            val m = model()
            at(300_000)
            back(m)
            at(15_000)
            at(15_250)
            assertEquals("Skip intro", m.label)
            assertTrue("seekTo=40000" !in fake.calls)
            m.dispose()
            runCurrent()
        }
    }

    @Test
    fun aSegmentAheadOfWhereTheUserWentBackToIsStillSkipped() = runTest {
        automatically(SegmentKind.Intro)
        val m = model()
        at(300_000)
        m.seekTo(5_000)
        at(5_000)
        at(10_000)
        assertEquals("seekTo=40000", seeks().last())
        m.dispose()
    }

    @Test
    fun segmentsThatFollowEachOtherAreSkippedOneAfterTheOther() = runTest {
        automatically(SegmentKind.Recap, SegmentKind.Intro)
        val m = model(segments = { listOf(MediaSegment(SegmentKind.Recap, 0, 10_000), intro) })
        at(100)
        assertEquals(listOf("seekTo=10000", "seekTo=40000"), seeks())
        at(10_000)
        at(40_000)
        assertEquals(2, seeks().size)
        assertEquals("Intro skipped", m.label)
        m.dispose()
    }

    @Test
    fun aPausedPlayerStaysWhereItIsUntilItPlays() = runTest {
        automatically(SegmentKind.Intro)
        val m = model()
        at(9_000)
        at(12_000, PlayerStatus.Paused)
        assertEquals(emptyList(), seeks())
        assertNull(m.label)
        at(12_000)
        assertEquals(listOf("seekTo=40000"), seeks())
        m.dispose()
    }

    @Test
    fun aSettingHoldsAtOnceForItsKind() = runTest {
        val m = model()
        at(20_000)
        assertEquals("Skip intro", m.label)
        actions[SegmentKind.Intro] = SegmentAction.Nothing
        at(20_250)
        assertNull(m.label)
        actions[SegmentKind.Intro] = SegmentAction.Skip
        at(20_500)
        assertEquals(listOf("seekTo=40000"), seeks())
        m.dispose()
    }

    @Test
    fun creditsAreSkippedToTheNextEpisodeAndInTheTranscodeToo() = runTest {
        automatically(SegmentKind.Credits)
        val m = model(resolver = transcodes)
        at(549_000)
        at(550_100)
        assertEquals(listOf("begin e1", "end $length of $length ended=true", "begin e2"), reports)
        assertEquals(emptyList(), seeks())
        assertNull(m.label)
        m.dispose()
        runCurrent()

        reports.clear()
        val film = model("m1")
        at(549_000)
        at(550_100)
        assertEquals(1, left)
        assertEquals("end $length of $length ended=true", reports.last())
        film.dispose()
    }

    @Test
    fun theNextEpisodesIntroIsSkippedTooAndALockedPlayerSkipsAsWell() = runTest {
        automatically(SegmentKind.Intro, SegmentKind.Credits)
        val m = model()
        m.setLocked(true)
        at(11_000)
        at(40_000)
        at(551_000)
        assertEquals("begin e2", reports.last())
        at(11_000)
        assertEquals(listOf("seekTo=40000", "seekTo=40000"), seeks())
        m.dispose()
    }

    @Test
    fun theSleepTimerThatRanOutSkipsNothingAnyMore() = runTest {
        automatically(SegmentKind.Credits)
        val m = model()
        m.setSleepTimer(1)
        at(540_000)
        advanceTimeBy(1_500)
        runCurrent()
        at(551_000)
        assertEquals(listOf("begin e1", "end 540000 of $length ended=false"), reports)
        m.dispose()
    }

    @Test
    fun theKeyDoesNothingWithoutAButton() = runTest {
        automatically(SegmentKind.Recap)
        val m = model(segments = { listOf(MediaSegment(SegmentKind.Recap, 0, 10_000), intro) })
        at(5_000)
        at(10_000)
        assertEquals("Recap skipped", m.label)
        skip(m) // the intro plays, but its button isn't there yet
        assertEquals(listOf("seekTo=10000"), seeks())
        advanceTimeBy(6_001)
        runCurrent()
        assertEquals("Skip intro", m.label)
        skip(m)
        assertEquals("seekTo=40000", seeks().last())
        m.dispose()
        runCurrent()

        fake.calls.clear()
        automatically(SegmentKind.Intro)
        val paused = model()
        at(9_000)
        at(12_000, PlayerStatus.Paused)
        assertNull(paused.label)
        skip(paused)
        assertEquals(emptyList(), seeks()) // it goes by itself once it plays
        paused.dispose()
    }

    @Test
    fun theControlsStayHiddenForAnAutomaticSkipAndItsUndo() = runTest {
        automatically(SegmentKind.Intro)
        val m = model(resolver = transcodes)
        watching(m, 5_000, durationMs = 30_000)
        at(10_100, durationMs = 30_000)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf(0L, 40_000L), transcodes.starts)
        at(0, PlayerStatus.Loading, durationMs = 0)
        at(0, durationMs = 30_000)
        assertEquals("Intro skipped", m.label)
        assertFalse(m.ui.value.controlsVisible)
        m.onAction(PlayerAction.UndoSkip)
        runCurrent()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf(0L, 40_000L, 10_100L), transcodes.starts)
        at(0, PlayerStatus.Loading, durationMs = 0)
        assertFalse(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun creditsThatGoByThemselvesLetTheAppWaitForTheNextEpisode() = runTest {
        automatically(SegmentKind.Credits)
        val m = model(episodes = { _, _ -> CompletableDeferred<List<BaseItemDto>>().await() })
        at(551_000)
        assertTrue(m.ui.value.waitsForNext)
        assertEquals("pauseAtEnd", fake.calls.last()) // on iOS it asks for time in the background
        m.dispose()
    }

    @Test
    fun aDownloadSkipsWithItsSavedSegmentsWhateverTheServerSays() = runTest {
        val answer = CompletableDeferred<List<MediaSegment>>()
        val local = PlaybackResolver { direct(it).copy(source = PlaybackSource.Local("/d/$it.mkv"), mediaSourceId = null, savedSegments = listOf(intro)) }
        val m = model(resolver = local, segments = { answer.await() })
        at(20_000)
        assertEquals("Skip intro", m.label) // before the server has answered
        answer.completeExceptionally(IllegalStateException("offline"))
        runCurrent()
        assertEquals("Skip intro", m.label)
        m.dispose()
        runCurrent()

        val other = model(resolver = local, segments = { listOf(credits) }) // what the server says now counts
        at(20_000)
        assertNull(other.label)
        at(560_000)
        assertEquals("Next episode", other.label)
        other.dispose()
    }
}
