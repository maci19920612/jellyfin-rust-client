package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.platform.WindowController
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.SubtitlePrefs
import dev.jellyfinrust.client.playback.Track
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerModelTest {
    private val fake = FakeVideoPlayer()
    private val resolved = ResolvedPlayback(
        movie("m1", "Test Movie"), PlaybackSource.Remote("http://h/v"), emptyList(), 5_000, "ms1",
    )

    private val reporter = FakeReporter()
    private val window = FakeWindowController()

    private fun TestScope.model(
        resolver: PlaybackResolver = PlaybackResolver { resolved },
        createPlayer: () -> VideoPlayer? = { fake },
        beforeResolve: suspend () -> Unit = {},
        episodes: suspend (BaseItemDto, Boolean) -> List<BaseItemDto> = { _, _ -> emptyList() },
        startId: String = "m1",
        offline: Flow<Boolean> = flowOf(false),
        afterStop: suspend () -> Unit = { reporter.events += "flushed" },
        exitApp: () -> Boolean = { reporter.events += "exit"; true },
        restart: Boolean = false,
        leave: () -> Unit = { reporter.events += "leave" },
        batterySaver: StateFlow<Boolean> = MutableStateFlow(false),
    ): PlayerModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        // A child of backgroundScope, so its endless progress loop stops even when an assertion fails before dispose().
        val context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job])
        return PlayerModel(startId, resolver, createPlayer, reporter, window, context, dispatcher, beforeResolve = beforeResolve, episodes = episodes, offline = offline,
            sleepClock = { testScheduler.currentTime }, sleepMinuteMs = 1_000, afterStop = afterStop, exitApp = exitApp,
            restart = restart, leave = leave, batterySaver = batterySaver,
        )
    }

    private fun play(status: PlayerStatus, positionMs: Long = 0, durationMs: Long = 60_000, volume: Int = 100) {
        fake.state.value = PlayerState(status = status, positionMs = positionMs, durationMs = durationMs, volume = volume)
    }

    @Test
    fun opensTheResolvedSource() = runTest {
        val m = model()
        runCurrent()
        assertEquals(Triple(resolved.source, resolved.subtitles, 5_000L), fake.opened)
        assertEquals("Test Movie", m.ui.value.title)
        assertNull(m.ui.value.episodeTitle)
        assertEquals(fake, m.videoPlayer.value)
        play(PlayerStatus.Playing, positionMs = 1_000)
        runCurrent()
        assertEquals(1_000, m.ui.value.player.positionMs)
        m.dispose()
    }

    @Test
    fun restartOpensFromTheStartButReportsTheResumePointUntilItPlays() = runTest {
        val m = model(restart = true)
        runCurrent()
        assertEquals(0L, fake.opened?.third) // the resolved item has a resume point of 5 s
        // If nothing follows (the app dies) the server must keep the old resume point, not 0.
        assertTrue(reporter.events.any { it.endsWith("at=5000") })
        m.dispose()
    }

    @Test
    fun closingARestartBeforePlaybackStartsKeepsTheServersResumePoint() = runTest {
        val m = model(restart = true)
        runCurrent()
        fake.state.value = PlayerState(status = PlayerStatus.Loading, positionMs = 0)
        runCurrent()
        m.close()
        assertEquals("end 5000/0 ended=false", reporter.events.last())
        m.dispose()
    }

    @Test
    fun aRestartThatFailsToLoadKeepsTheServersResumePoint() = runTest {
        val m = model(restart = true)
        runCurrent()
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "Couldn't play this file.")
        runCurrent()
        m.dispose()
        // Reported when it failed, and once.
        assertEquals(listOf("end 5000/0 ended=false"), reporter.events.filter { it.startsWith("end") })
    }

    @Test
    fun aRestartThatPlayedReportsWhereItGot() = runTest {
        val m = model(restart = true)
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 12_000)
        runCurrent()
        m.close()
        assertEquals("end 12000/60000 ended=false", reporter.events.last())
        m.dispose()
    }

    @Test
    fun resolvesOnlyAfterEarlierPlaybackReportsAreSent() = runTest {
        var resolves = 0
        val previousStopSent = CompletableDeferred<Unit>()
        val m = model(resolver = { resolves++; resolved }, beforeResolve = { previousStopSent.await() })
        runCurrent()
        assertEquals(0, resolves) // the server doesn't have the position from the last playback yet
        assertNull(fake.opened)
        previousStopSent.complete(Unit)
        runCurrent()
        assertEquals(1, resolves)
        assertEquals(5_000L, fake.opened?.third)
        m.dispose()
    }

    @Test
    fun episodeTitleNamesTheSeries() = runTest {
        val m = model(resolver = { resolved.copy(item = episode("e1", number = 2, name = "Pilot")) })
        runCurrent()
        assertEquals("Series s1", m.ui.value.title)
        assertEquals("S1:E2 - Pilot", m.ui.value.episodeTitle)
        m.dispose()
    }

    @Test
    fun controlsHideAfter3s() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        runCurrent()
        assertTrue(m.ui.value.controlsVisible)
        advanceTimeBy(2_999)
        assertTrue(m.ui.value.controlsVisible)
        advanceTimeBy(2)
        assertFalse(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun controlsStayWhilePaused() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Paused)
        runCurrent()
        advanceTimeBy(10_000)
        assertTrue(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun activityShowsControls() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        advanceTimeBy(3_500)
        assertFalse(m.ui.value.controlsVisible)
        m.onUserActivity()
        assertTrue(m.ui.value.controlsVisible)
        advanceTimeBy(2_000)
        m.onUserActivity() // more movement restarts the 3 s
        advanceTimeBy(2_500)
        assertTrue(m.ui.value.controlsVisible)
        advanceTimeBy(600)
        assertFalse(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun anOpenMenuKeepsTheControls() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        runCurrent()
        m.setMenuOpen(true)
        advanceTimeBy(10_000)
        assertTrue(m.ui.value.controlsVisible)
        m.setMenuOpen(false) // closing the menu counts as activity
        advanceTimeBy(2_999)
        assertTrue(m.ui.value.controlsVisible)
        advanceTimeBy(2)
        assertFalse(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun aLevelSwipeLeavesTheControlsAsTheyWereAndRestartsTheirTime() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        advanceTimeBy(2_000)
        m.setLevelSwiping(true)
        advanceTimeBy(10_000)
        assertTrue(m.ui.value.controlsVisible) // the screen hides them meanwhile
        m.setLevelSwiping(false)
        advanceTimeBy(2_999)
        assertTrue(m.ui.value.controlsVisible)
        advanceTimeBy(2)
        assertFalse(m.ui.value.controlsVisible)
        // Hidden before: neither the swipe nor what it changes shows them.
        m.setLevelSwiping(true)
        m.setVolume(30)
        m.onAction(PlayerAction.ToggleMute)
        m.setLevelSwiping(false)
        runCurrent()
        assertFalse(m.ui.value.controlsVisible)
        // But what shows them for good does, once the swipe is over.
        m.setLevelSwiping(true)
        play(PlayerStatus.Paused)
        runCurrent()
        m.setLevelSwiping(false)
        advanceTimeBy(10_000)
        assertTrue(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun aLevelSwipeThatEndsWithTheLockLeavesTheControlsTheirTimeAfterUnlocking() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        runCurrent()
        m.setLevelSwiping(true)
        m.setLocked(true)
        m.setLevelSwiping(false) // the lock ends the swipe
        advanceTimeBy(10_000)
        m.setLocked(false)
        assertTrue(m.ui.value.controlsVisible)
        advanceTimeBy(2_999)
        assertTrue(m.ui.value.controlsVisible)
        advanceTimeBy(2)
        assertFalse(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun aPauseToBufferDuringALevelSwipeDoesNotHideTheControls() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        runCurrent()
        m.setLevelSwiping(true)
        play(PlayerStatus.Buffering)
        runCurrent()
        play(PlayerStatus.Playing)
        advanceTimeBy(5_000)
        m.setLevelSwiping(false)
        assertTrue(m.ui.value.controlsVisible)
        advanceTimeBy(3_001)
        assertFalse(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun aHeldHoverOrDragOnTheSeekBarKeepsTheControls() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        runCurrent()
        m.setSeekBarActive(true)
        advanceTimeBy(10_000)
        assertTrue(m.ui.value.controlsVisible)
        // Every other thing that schedules a hide leaves them too: activity, and a state change back to playing.
        m.onUserActivity()
        play(PlayerStatus.Buffering)
        runCurrent()
        play(PlayerStatus.Playing)
        runCurrent()
        advanceTimeBy(10_000)
        assertTrue(m.ui.value.controlsVisible)
        m.setSeekBarActive(false) // letting go counts as activity
        advanceTimeBy(2_999)
        assertTrue(m.ui.value.controlsVisible)
        advanceTimeBy(2)
        assertFalse(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun pausingShowsControls() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        advanceTimeBy(3_500)
        play(PlayerStatus.Paused)
        runCurrent()
        assertTrue(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun nullPlayerShowsUnsupported() = runTest {
        val m = model(createPlayer = { null })
        runCurrent()
        assertEquals("Playback isn't supported on this device yet.", m.ui.value.error)
        m.dispose()
    }

    @Test
    fun playerThatFailsToStartShowsWhy() = runTest {
        val m = model(createPlayer = { throw IllegalStateException("The video player library is missing.") })
        runCurrent()
        assertEquals("The video player library is missing.", m.ui.value.error)
        m.dispose()
    }

    @Test
    fun resolveFailureShowsTheError() = runTest {
        val m = model(resolver = { throw ApiException.Network(IOException("down")) })
        runCurrent()
        assertEquals("Can't reach the server", m.ui.value.error)
        assertNull(fake.opened)
        m.dispose()
        runCurrent()
        assertTrue(fake.released)
    }

    @Test
    fun playerErrorIsShown() = runTest {
        val m = model()
        runCurrent()
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "Couldn't play this file.")
        runCurrent()
        assertEquals("Couldn't play this file.", m.ui.value.error)
        m.dispose()
    }

    @Test
    fun togglePauseFollowsTheState() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        runCurrent()
        m.togglePause()
        play(PlayerStatus.Paused)
        runCurrent()
        m.togglePause()
        assertEquals(listOf("open", "pause=true", "pause=false"), fake.calls)
        m.dispose()
    }

    @Test
    fun seekAndVolume() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, volume = 98)
        runCurrent()
        m.seekBy(-10_000)
        m.seekTo(30_000)
        m.volumeBy(5)
        m.volumeBy(-200)
        assertEquals(listOf("open", "seekBy=-10000", "seekTo=30000", "volume=100", "volume=0"), fake.calls)
        m.dispose()
    }

    @Test
    fun aSeekShowsItsTargetUntilThePlayerGetsThere() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 10_000)
        runCurrent()
        m.seekTo(40_000)
        assertEquals(40_000, m.ui.value.player.positionMs)
        play(PlayerStatus.Playing, positionMs = 10_250) // the player hasn't seeked yet
        runCurrent()
        assertEquals(40_000, m.ui.value.player.positionMs)
        play(PlayerStatus.Playing, positionMs = 40_100)
        runCurrent()
        assertEquals(40_100, m.ui.value.player.positionMs)
        play(PlayerStatus.Playing, positionMs = 40_350)
        runCurrent()
        assertEquals(40_350, m.ui.value.player.positionMs)
        m.dispose()
    }

    @Test
    fun aShortSeekBackIsNotTakenAsDoneBeforeThePlayerMoved() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 10_000)
        runCurrent()
        m.seekTo(8_000)
        play(PlayerStatus.Playing, positionMs = 10_250)
        runCurrent()
        assertEquals(8_000, m.ui.value.player.positionMs)
        play(PlayerStatus.Playing, positionMs = 8_100)
        runCurrent()
        assertEquals(8_100, m.ui.value.player.positionMs)
        m.dispose()
    }

    @Test
    fun aSecondSeekShowsItsOwnTargetWhileTheFirstArrives() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 1_000)
        runCurrent()
        m.seekTo(20_000)
        m.seekTo(50_000)
        play(PlayerStatus.Playing, positionMs = 20_000)
        runCurrent()
        assertEquals(50_000, m.ui.value.player.positionMs)
        m.seekBy(-30_000) // the player steps from 50 s once it is there
        assertEquals(20_000, m.ui.value.player.positionMs)
        m.dispose()
    }

    @Test
    fun aSeekWhileTheNextEpisodeLoadsIsNotCarriedIntoIt() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val m = model(resolver = { id -> if (id == "e2") gate.await(); episodeResolver.resolve(id) }, startId = "e1", episodes = { _, _ -> series })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 10_000)
        runCurrent()
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        m.seekTo(40_000)
        gate.complete(Unit)
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 100)
        runCurrent()
        assertEquals(100, m.ui.value.player.positionMs)
        assertTrue(fake.calls.none { it.startsWith("seekTo") }, fake.calls.toString())
        m.dispose()
    }

    @Test
    fun progressReportsWhereThePlayerIsNotWhereASeekIsGoing() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 10_000)
        advanceTimeBy(9_000)
        runCurrent()
        m.seekTo(40_000)
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals("progress 10000/60000 paused=false", reporter.events.last())
        m.dispose()
    }

    @Test
    fun aSeekOfAFractionOfASecondDoesNotHoldTheBar() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 10_000)
        runCurrent()
        m.seekTo(9_800)
        play(PlayerStatus.Playing, positionMs = 10_050) // seeked, and played on for the 250 ms between two positions
        runCurrent()
        assertEquals(10_050, m.ui.value.player.positionMs)
        m.dispose()
    }

    @Test
    fun aSeekThatNeverHappensStopsHidingWhereThePlayerIs() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 10_000)
        runCurrent()
        m.seekTo(40_000)
        advanceTimeBy(6_000)
        runCurrent()
        assertEquals(10_000, m.ui.value.player.positionMs)
        m.dispose()
    }

    @Test
    fun disposeReleasesThePlayer() = runTest {
        val m = model()
        runCurrent()
        m.dispose()
        runCurrent()
        assertTrue(fake.released)
    }

    @Test
    fun disposeBeforeThePlayerExistsStillReleasesIt() = runTest {
        val m = model()
        m.dispose() // the player is still being created
        runCurrent()
        assertTrue(fake.released)
        assertNull(fake.opened)
    }

    @Test
    fun beginsReportingWhenOpened() = runTest {
        val m = model()
        runCurrent()
        assertEquals(listOf("begin m1 ms1 local=false at=5000"), reporter.events)
        m.dispose()
    }

    @Test
    fun progressEvery10s() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 1_000)
        advanceTimeBy(10_001)
        play(PlayerStatus.Playing, positionMs = 11_000)
        advanceTimeBy(10_000)
        assertEquals(listOf("begin m1 ms1 local=false at=5000", "progress 1000/60000 paused=false", "progress 11000/60000 paused=false"), reporter.events)
        m.dispose()
    }

    @Test
    fun periodicProgressReportsWaitLongerInBatterySaverAndSwitchBackWhenTurnedOff() = runTest {
        val batterySaver = MutableStateFlow(true)
        val m = model(batterySaver = batterySaver)
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 1_000)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(listOf("begin m1 ms1 local=false at=5000"), reporter.events, "no periodic progress report at 10 s while battery saver is active")

        play(PlayerStatus.Playing, positionMs = 61_000)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(listOf("begin m1 ms1 local=false at=5000", "progress 61000/60000 paused=false"), reporter.events)

        // Turning battery saver off mid-interval resumes the 10 s cadence immediately.
        advanceTimeBy(5_000)
        batterySaver.value = false
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(3, reporter.events.size)
        m.dispose()
    }

    @Test
    fun pauseSeekAndStopStillReportImmediatelyInBatterySaver() = runTest {
        val batterySaver = MutableStateFlow(true)
        val m = model(batterySaver = batterySaver)
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 5_000)
        runCurrent()

        m.seekTo(25_000)
        play(PlayerStatus.Playing, positionMs = 25_000)
        runCurrent()
        assertEquals("progress 25000/60000 paused=false", reporter.events.last())

        m.seekBy(10_000)
        play(PlayerStatus.Playing, positionMs = 35_000)
        runCurrent()
        assertEquals("progress 35000/60000 paused=false", reporter.events.last())

        play(PlayerStatus.Paused, positionMs = 36_000)
        runCurrent()
        assertEquals("progress 36000/60000 paused=true", reporter.events.last())

        m.close()
        assertEquals("end 36000/60000 ended=false", reporter.events.last())
        m.dispose()
    }

    @Test
    fun aSeekIsReportedWhenThePlayerIsThereAndOnce() = runTest {
        fun at(positionMs: Long) {
            play(PlayerStatus.Playing, positionMs)
            runCurrent()
        }
        val m = model(batterySaver = MutableStateFlow(true))
        runCurrent()
        at(5_000)
        val before = reporter.events.size

        m.seekTo(40_000)
        runCurrent()
        at(6_500) // not there yet
        assertEquals(before, reporter.events.size)
        at(39_000)
        at(41_000)
        assertEquals(listOf("progress 39000/60000 paused=false"), reporter.events.drop(before))

        // Two skips in a row: one report, of where the second led, also when the player passes the first one's place.
        m.seekBy(-10_000)
        m.seekBy(-10_000)
        at(31_000)
        at(21_000)
        at(22_000)
        assertEquals(listOf("progress 39000/60000 paused=false", "progress 21000/60000 paused=false"), reporter.events.drop(before))

        // A skip past the start ends there.
        at(3_000)
        m.seekBy(-10_000)
        at(100)
        assertEquals("progress 100/60000 paused=false", reporter.events.last())
        m.dispose()
    }

    @Test
    fun aSeekThatLandsElsewhereIsReportedWhereItLandedAndForgotten() = runTest {
        val m = model(batterySaver = MutableStateFlow(true))
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 5_000)
        runCurrent()
        val before = reporter.events.size
        m.seekTo(40_000)
        play(PlayerStatus.Playing, positionMs = 34_000) // a key frame before it
        runCurrent()
        assertEquals(before, reporter.events.size)
        advanceTimeBy(5_001)
        assertEquals(listOf("progress 34000/60000 paused=false"), reporter.events.drop(before))
        play(PlayerStatus.Playing, positionMs = 40_000) // just played there
        runCurrent()
        assertEquals(before + 1, reporter.events.size)
        m.dispose()
    }

    @Test
    fun noTimedProgressWhilePaused() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Paused, positionMs = 4_000)
        advanceTimeBy(30_000)
        // One report for the pause itself, then nothing.
        assertEquals(listOf("begin m1 ms1 local=false at=5000", "progress 4000/60000 paused=true"), reporter.events)
        m.dispose()
    }

    @Test
    fun endReportedOnClose() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 30_000)
        runCurrent()
        m.close()
        m.dispose()
        runCurrent()
        assertEquals(listOf("begin m1 ms1 local=false at=5000", "end 30000/60000 ended=false"), reporter.events)
        assertTrue("stop" in fake.calls)
    }

    @Test
    fun aMovieThatEndsIsReportedFinishedAndThePlayerIsLeft() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 59_000)
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        // The report is made first: the screen behind waits for those that are on their way before it reads the watched state.
        assertEquals(listOf("begin m1 ms1 local=false at=5000", "end 60000/60000 ended=true", "flushed", "leave"), reporter.events)
        assertEquals("stop", fake.calls.last())
        m.dispose()
        assertEquals(1, reporter.events.count { it.startsWith("end") })
    }

    @Test
    fun theEndLeavesTheFullscreenThePlayerEntered() = runTest {
        val m = model()
        runCurrent()
        m.onAction(PlayerAction.ToggleFullscreen)
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertFalse(window.isFullscreen.value)
        m.dispose()
    }

    @Test
    fun aPlayerLeftAtTheEndIsReleasedOnceItsStopReportIsSent() = runTest {
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() })
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertEquals("leave", reporter.events.last()) // at once, whatever the report takes
        m.dispose()
        runCurrent()
        assertFalse(fake.released) // stopped, but still there: on iOS it is what gives the app time in the background
        sent.complete(Unit)
        runCurrent()
        assertTrue(fake.released)
    }

    @Test
    fun closingBeforePlaybackStartsKeepsTheResumePosition() = runTest {
        val m = model()
        runCurrent()
        fake.state.value = PlayerState(status = PlayerStatus.Loading, positionMs = 0)
        runCurrent()
        m.close()
        assertEquals("end 5000/0 ended=false", reporter.events.last())
        m.dispose()
    }

    @Test
    fun aFailedFileKeepsTheResumePosition() = runTest {
        val m = model()
        runCurrent()
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "Couldn't play this file.")
        runCurrent()
        m.dispose()
        // Reported when it failed, and once.
        assertEquals(listOf("end 5000/0 ended=false"), reporter.events.filter { it.startsWith("end") })
    }

    @Test
    fun anErrorAfterWatchingKeepsTheLastPosition() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 50_000)
        runCurrent()
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "Couldn't play this file.") // the network dropped
        runCurrent()
        assertEquals(listOf("end 50000/0 ended=false"), reporter.events.filter { it.startsWith("end") }) // when it failed
        m.close()
        m.dispose()
        assertEquals(1, reporter.events.count { it.startsWith("end") })
    }

    @Test
    fun disposeWithoutCloseStillEnds() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 5_000)
        runCurrent()
        m.dispose()
        assertEquals("end 5000/60000 ended=false", reporter.events.last())
    }

    @Test
    fun fullscreenActions() = runTest {
        val m = model()
        runCurrent()
        m.onAction(PlayerAction.ToggleFullscreen)
        runCurrent()
        assertTrue(m.ui.value.fullscreen)
        m.onAction(PlayerAction.ToggleFullscreen)
        runCurrent()
        assertFalse(m.ui.value.fullscreen)
        m.onAction(PlayerAction.ToggleFullscreen)
        m.onAction(PlayerAction.ExitFullscreen)
        runCurrent()
        assertFalse(window.isFullscreen.value)
        m.dispose()
    }

    @Test
    fun leavingThePlayerLeavesFullscreen() = runTest {
        val m = model()
        runCurrent()
        m.onAction(PlayerAction.ToggleFullscreen)
        m.close()
        assertFalse(window.isFullscreen.value)
        m.dispose()
    }

    @Test
    fun aPlayerThatIsGoneWithoutCloseLeavesFullscreen() = runTest {
        val m = model()
        runCurrent()
        m.onAction(PlayerAction.ToggleFullscreen)
        m.dispose()
        assertFalse(window.isFullscreen.value)
    }

    @Test
    fun fullscreenStaysAfterAnErrorUntilThePlayerIsClosed() = runTest {
        val m = model()
        runCurrent()
        m.onAction(PlayerAction.ToggleFullscreen)
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "Couldn't play this file.")
        runCurrent()
        assertTrue(window.isFullscreen.value)
        m.close()
        assertFalse(window.isFullscreen.value)
        m.dispose()
    }

    @Test
    fun fullscreenTheUserChoseBeforeStays() = runTest {
        window.setFullscreen(true) // the user went fullscreen on the home screen
        val m = model()
        runCurrent()
        m.close()
        m.dispose()
        assertTrue(window.isFullscreen.value)
    }

    @Test
    fun actionsReachThePlayer() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        runCurrent()
        m.onAction(PlayerAction.TogglePause)
        m.onAction(PlayerAction.SeekBy(10_000))
        m.onAction(PlayerAction.VolumeBy(-5))
        m.onAction(PlayerAction.ToggleMute)
        m.selectAudio(2)
        m.selectSubtitle(null)
        m.setVolume(150)
        assertEquals(
            listOf("open", "pause=true", "seekBy=10000", "volume=95", "muted=true", "audio=2", "subtitle=null", "volume=100"),
            fake.calls,
        )
        m.dispose()
    }

    // --- Previous and next episode ---------------------------------------------------------------

    private val series = listOf(
        episode("e1", season = 1, number = 1), episode("e2", season = 1, number = 2), episode("e3", season = 2, number = 1),
    )
    private val byId = series.associateBy { it.id }
    private val episodeResolver = PlaybackResolver { id -> resolved.copy(item = byId.getValue(id), mediaSourceId = "ms-$id", startPositionMs = if (id == "e1") 0 else 7_000) }

    private fun TestScope.episodeModel(startId: String, episodes: suspend (BaseItemDto, Boolean) -> List<BaseItemDto> = { _, _ -> series }) =
        model(resolver = episodeResolver, episodes = episodes, startId = startId)

    @Test
    fun anEpisodeKnowsItsNeighbours() = runTest {
        val m = episodeModel("e2")
        runCurrent()
        assertTrue(m.ui.value.isEpisode)
        assertEquals("e1", m.ui.value.previous?.id)
        assertEquals("e3", m.ui.value.next?.id)
        m.dispose()
    }

    @Test
    fun theFirstEpisodeHasNoPreviousAndTheLastNoNext() = runTest {
        val first = episodeModel("e1")
        runCurrent()
        assertTrue(first.ui.value.isEpisode)
        assertNull(first.ui.value.previous)
        assertEquals("e2", first.ui.value.next?.id)
        first.dispose()
        val last = episodeModel("e3")
        runCurrent()
        assertNull(last.ui.value.next)
        assertEquals("e2", last.ui.value.previous?.id)
        last.dispose()
    }

    @Test
    fun aMovieHasNoEpisodeControlsAndAsksForNoEpisodes() = runTest {
        var asked = false
        val m = model(episodes = { _, _ -> asked = true; series })
        runCurrent()
        assertFalse(m.ui.value.isEpisode)
        assertNull(m.ui.value.next)
        assertFalse(asked)
        m.dispose()
    }

    @Test
    fun episodesThatCantBeListedLeaveBothButtonsDisabled() = runTest {
        val m = episodeModel("e2", episodes = { _, _ -> throw IOException("offline") })
        runCurrent()
        assertTrue(m.ui.value.isEpisode)
        assertNull(m.ui.value.previous)
        assertNull(m.ui.value.next)
        m.dispose()
    }

    @Test
    fun theResolvedTrickplayShowsInTheUiAndIsDroppedWhileSwitching() = runTest {
        val tp = dev.jellyfinrust.client.playback.Trickplay(
            "http://h", "e1", "e1", listOf(dev.jellyfinrust.client.api.TrickplayInfoDto(320, 180, 10, 10, 6, 10_000, 1)),
        )
        val m = model(resolver = { id -> episodeResolver.resolve(id).copy(trickplay = tp.copy(itemId = id)) }, startId = "e1", episodes = { _, _ -> series })
        runCurrent()
        assertEquals("e1", m.ui.value.trickplay?.itemId)
        m.onAction(PlayerAction.NextEpisode)
        assertEquals(null, m.ui.value.trickplay)
        runCurrent()
        assertEquals("e2", m.ui.value.trickplay?.itemId)
        m.dispose()
    }

    @Test
    fun theResolvedStreamsShowInTheUiAndAreDroppedWhileSwitching() = runTest {
        fun streams(id: String) = listOf(dev.jellyfinrust.client.api.MediaStream(1, "Audio", "aac", "eng", title = id))
        val m = model(resolver = { id -> episodeResolver.resolve(id).copy(streams = streams(id)) }, startId = "e1", episodes = { _, _ -> series })
        runCurrent()
        assertEquals(streams("e1"), m.ui.value.streams)
        m.onAction(PlayerAction.NextEpisode)
        assertEquals(emptyList(), m.ui.value.streams)
        runCurrent()
        assertEquals(streams("e2"), m.ui.value.streams)
        m.dispose()
    }

    private val trackStreams = listOf(
        dev.jellyfinrust.client.api.MediaStream(1, "Audio", "ac3", "eng"),
        dev.jellyfinrust.client.api.MediaStream(2, "Audio", "aac", "hun", isDefault = true),
        dev.jellyfinrust.client.api.MediaStream(3, "Subtitle", "subrip", "eng"),
        dev.jellyfinrust.client.api.MediaStream(4, "Subtitle", "srt", "hun", isExternal = true),
    )

    private fun tracks(audioSelected: Int = 1, subtitles: List<Track> = listOf(Track(1, null, "eng", "subrip", false, external = false))) = PlayerState(
        status = PlayerStatus.Playing, durationMs = 60_000,
        audioTracks = listOf(Track(1, null, "eng", "ac3", audioSelected == 1, external = false), Track(2, null, "hun", "aac", audioSelected == 2, external = false)),
        subtitleTracks = subtitles,
    )

    private val externalHungarian = Track(2, "HUN (srt)", "hun", "subrip", false, external = true, streamIndex = 4)

    @Test
    fun theWebsDefaultAudioTrackIsSelectedOnceTheTracksAreKnown() = runTest {
        val m = model(resolver = { resolved.copy(streams = trackStreams) })
        runCurrent()
        assertTrue(fake.calls.none { it.startsWith("audio=") })
        fake.state.value = tracks(audioSelected = 1)
        runCurrent()
        assertEquals(1, fake.calls.count { it == "audio=2" }) // the Hungarian one is flagged default
        fake.state.value = tracks(audioSelected = 2)
        runCurrent()
        assertEquals(1, fake.calls.count { it.startsWith("audio=") }) // asked once, not on every update
        m.dispose()
    }

    @Test
    fun anAudioTrackThatIsAlreadyTheDefaultIsLeftAlone() = runTest {
        val m = model(resolver = { resolved.copy(streams = trackStreams) })
        runCurrent()
        fake.state.value = tracks(audioSelected = 2)
        runCurrent()
        assertTrue(fake.calls.none { it.startsWith("audio=") })
        m.dispose()
    }

    @Test
    fun subtitlesStayOffWithoutPreferences() = runTest {
        val m = model(resolver = { resolved.copy(streams = trackStreams) })
        runCurrent()
        fake.state.value = tracks(subtitles = listOf(Track(1, null, "eng", "subrip", false, external = false), externalHungarian))
        runCurrent()
        assertTrue(fake.calls.none { it.startsWith("subtitle=") })
        m.dispose()
    }

    @Test
    fun thePreferredSubtitleIsSelectedWhenItsTrackAppearsEvenLate() = runTest {
        val m = model(resolver = { resolved.copy(streams = trackStreams, subtitles = listOf(hungarianFile), subtitlePrefs = SubtitlePrefs("hun", "Default")) })
        runCurrent()
        // Only the embedded English one has loaded: the external Hungarian file is still downloading.
        fake.state.value = tracks(subtitles = listOf(Track(1, null, "eng", "subrip", false, external = false)))
        runCurrent()
        assertTrue(fake.calls.none { it.startsWith("subtitle=") })
        fake.state.value = tracks(subtitles = listOf(Track(1, null, "eng", "subrip", false, external = false), externalHungarian))
        runCurrent()
        assertEquals(1, fake.calls.count { it == "subtitle=2" })
        fake.state.value = tracks(subtitles = listOf(Track(1, null, "eng", "subrip", false, external = false), externalHungarian.copy(selected = true)))
        runCurrent()
        assertEquals(1, fake.calls.count { it.startsWith("subtitle=") })
        m.dispose()
    }

    private val hungarianFile = dev.jellyfinrust.client.playback.ExternalSubtitle("http://h/s/4.srt", "HUN (srt)", "hun", index = 4)

    @Test
    fun theHuntForThePreferredSubtitleEndsOnceEveryExternalFileHasLoaded() = runTest {
        val m = model(resolver = { resolved.copy(streams = trackStreams, subtitles = listOf(hungarianFile), subtitlePrefs = SubtitlePrefs("hun", "Default")) })
        runCurrent()
        // The one external file has loaded, yet it is not the stream wanted (it says English): it isn't coming.
        fake.state.value = tracks(subtitles = listOf(Track(1, null, "eng", "subrip", false, external = false), externalHungarian.copy(language = "eng")))
        runCurrent()
        fake.state.value = tracks(subtitles = listOf(Track(1, null, "eng", "subrip", false, external = false), externalHungarian))
        runCurrent()
        assertTrue(fake.calls.none { it.startsWith("subtitle=") })
        m.dispose()
    }

    @Test
    fun aSlowFileStillGetsItsPreferredEmbeddedSubtitleWhenItsTracksComeLate() = runTest {
        val m = model(resolver = { resolved.copy(streams = trackStreams, subtitlePrefs = SubtitlePrefs("eng", "Default")) })
        runCurrent()
        fake.state.value = PlayerState(status = PlayerStatus.Loading) // the file is loading: no tracks yet
        runCurrent()
        testScheduler.advanceTimeBy(15_000) // the tracks are not known until the file has loaded
        runCurrent()
        fake.state.value = tracks(subtitles = listOf(Track(1, null, "eng", "subrip", false, external = false)))
        runCurrent()
        assertEquals(1, fake.calls.count { it == "subtitle=1" })
        m.dispose()
    }

    @Test
    fun theHuntForThePreferredSubtitleEndsAfterABoundedTime() = runTest {
        val m = model(resolver = { resolved.copy(streams = trackStreams, subtitles = listOf(hungarianFile), subtitlePrefs = SubtitlePrefs("hun", "Default")) })
        runCurrent()
        fake.state.value = tracks(subtitles = listOf(Track(1, null, "eng", "subrip", false, external = false)))
        runCurrent()
        testScheduler.advanceTimeBy(60_000) // the file never loads
        runCurrent()
        fake.state.value = tracks(subtitles = listOf(Track(1, null, "eng", "subrip", false, external = false), externalHungarian))
        runCurrent()
        assertTrue(fake.calls.none { it.startsWith("subtitle=") })
        m.dispose()
    }

    @Test
    fun aChoiceTheUserMakesIsNotOverriddenByTheDefaults() = runTest {
        val m = model(resolver = { resolved.copy(streams = trackStreams, subtitlePrefs = SubtitlePrefs("hun", "Default")) })
        runCurrent()
        fake.state.value = tracks(subtitles = listOf(Track(1, null, "eng", "subrip", false, external = false)))
        runCurrent()
        m.selectSubtitle(null) // Off, before the Hungarian file has loaded
        m.selectAudio(1)
        fake.state.value = tracks(subtitles = listOf(Track(1, null, "eng", "subrip", false, external = false), externalHungarian))
        runCurrent()
        // The default audio came with the first tracks; once the user chose, the Hungarian subtitle was not turned on.
        assertEquals(listOf("audio=2", "subtitle=null", "audio=1"), fake.calls.filter { it.startsWith("subtitle=") || it.startsWith("audio=") })
        m.dispose()
    }

    @Test
    fun eachEpisodeStartsFromTheDefaultsAgain() = runTest {
        val m = model(resolver = { id -> episodeResolver.resolve(id).copy(streams = trackStreams) }, startId = "e1", episodes = { _, _ -> series })
        runCurrent()
        fake.state.value = tracks(audioSelected = 1)
        runCurrent()
        m.selectAudio(1) // the user went back to English in e1
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        fake.state.value = tracks(audioSelected = 1).copy(durationMs = 30_000)
        runCurrent()
        assertEquals(listOf("audio=2", "audio=1", "audio=2"), fake.calls.filter { it.startsWith("audio=") })
        m.dispose()
    }

    @Test
    fun nextStopsTheEpisodeAndPlaysTheNextFromTheStartEvenWithASavedPosition() = runTest {
        val m = episodeModel("e1")
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 30_000)
        runCurrent()
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        assertEquals(
            listOf("begin e1 ms-e1 local=false at=0", "end 30000/60000 ended=false", "begin e2 ms-e2 local=false at=0"),
            reporter.events,
        )
        assertEquals("Series s1", m.ui.value.title)
        assertEquals("S1:E2 - Episode e2", m.ui.value.episodeTitle)
        assertEquals("e1", m.ui.value.previous?.id)
        assertEquals("e3", m.ui.value.next?.id)
        assertEquals(2, fake.calls.count { it == "open" })
        assertEquals(0L, fake.opened?.third) // as the web: a switched-to episode starts over, though 7 s are saved
        m.dispose()
    }

    @Test
    fun nextFromTheLastOfASeasonGoesToTheNextSeasonAndPreviousComesBack() = runTest {
        val m = episodeModel("e2")
        runCurrent()
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        assertEquals("S2:E1 - Episode e3", m.ui.value.episodeTitle)
        m.onAction(PlayerAction.PreviousEpisode)
        runCurrent()
        assertEquals("S1:E2 - Episode e2", m.ui.value.episodeTitle)
        m.dispose()
    }

    @Test
    fun noNeighbourMeansNoSwitch() = runTest {
        val m = episodeModel("e1")
        runCurrent()
        m.onAction(PlayerAction.PreviousEpisode)
        runCurrent()
        assertEquals(1, fake.calls.count { it == "open" })
        assertEquals(listOf("begin e1 ms-e1 local=false at=0"), reporter.events)
        m.dispose()
    }

    @Test
    fun theNextEpisodeDoesNotWaitForTheStopReportToReachTheServer() = runTest {
        var gated = false
        val resolves = mutableListOf<String>()
        val m = model(
            resolver = { id -> resolves += id; resolved.copy(item = byId.getValue(id), mediaSourceId = "ms-$id") },
            beforeResolve = { if (gated) awaitCancellation() }, // a stalled server: the reports never finish
            episodes = { _, _ -> series }, startId = "e1",
        )
        runCurrent()
        gated = true
        play(PlayerStatus.Playing, positionMs = 30_000)
        runCurrent()
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        // It starts over at 0, so nothing it needs is in the stop report; the reporter keeps the reports in order.
        assertEquals(listOf("e1", "e2"), resolves)
        assertEquals(2, fake.calls.count { it == "open" })
        assertEquals(
            listOf("begin e1 ms-e1 local=false at=5000", "end 30000/60000 ended=false", "begin e2 ms-e2 local=false at=0"),
            reporter.events,
        )
        m.dispose()
    }

    @Test
    fun aLateStateOfTheOldFileDoesNotBecomeTheNewEpisodesPosition() = runTest {
        val m = episodeModel("e1")
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 30_000)
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 30_250) // the old file's last state, not yet seen by the model
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        play(PlayerStatus.Loading, positionMs = 0)
        runCurrent()
        m.close() // closed before the new file loaded
        assertEquals("end 0/60000 ended=false", reporter.events.last())
        m.dispose()
    }

    @Test
    fun aNewEpisodeThatFailsBeforeLoadingIsNotReportedAtTheOldPosition() = runTest {
        val m = episodeModel("e1")
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 30_000)
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 30_250)
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "bad file")
        runCurrent()
        assertEquals("end 0/0 ended=false", reporter.events.last { it.startsWith("end") }) // when it failed
        val ends = reporter.events.count { it.startsWith("end") }
        m.close()
        m.dispose()
        assertEquals(ends, reporter.events.count { it.startsWith("end") })
    }

    @Test
    fun switchingWhilePausedPlaysTheNewEpisode() = runTest {
        val m = episodeModel("e1")
        runCurrent()
        play(PlayerStatus.Paused, positionMs = 5_000)
        runCurrent()
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        // mpv keeps its pause across loadfile, so the switch unpauses first.
        val unpause = fake.calls.lastIndexOf("pause=false")
        assertTrue(unpause >= 0 && unpause < fake.calls.lastIndexOf("open"), fake.calls.toString())
        m.dispose()
    }

    private fun listFor(offline: Boolean) = if (offline) listOf(series[0], series[2]) else series

    @Test
    fun neighboursFollowTheConnectionMidEpisode() = runTest {
        val offline = MutableStateFlow(false)
        val m = model(resolver = episodeResolver, startId = "e1", offline = offline, episodes = { _, off -> listFor(off) })
        runCurrent()
        assertEquals("e2", m.ui.value.next?.id)
        offline.value = true
        runCurrent()
        assertEquals("e3", m.ui.value.next?.id) // e2 isn't on the device
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertEquals("S2:E1 - Episode e3", m.ui.value.episodeTitle)
        m.dispose()
    }

    @Test
    fun neighboursComeBackWhenTheConnectionDoes() = runTest {
        val offline = MutableStateFlow(true)
        val m = model(resolver = episodeResolver, startId = "e1", offline = offline, episodes = { _, off -> listFor(off) })
        runCurrent()
        assertEquals("e3", m.ui.value.next?.id)
        offline.value = false
        runCurrent()
        assertEquals("e2", m.ui.value.next?.id)
        m.dispose()
    }

    @Test
    fun aChangeDuringTheFirstLookupIsNotMissed() = runTest {
        val offline = MutableStateFlow(false)
        val m = model(
            resolver = episodeResolver, startId = "e1", offline = offline,
            episodes = { _, off -> if (!off) delay(5_000); listFor(off) }, // the online lookup is slow
        )
        runCurrent()
        offline.value = true // the connection drops while it runs
        runCurrent()
        advanceTimeBy(6_000)
        assertEquals("e3", m.ui.value.next?.id) // the slow, now stale, online answer is dropped
        m.dispose()
    }

    @Test
    fun theNextEpisodeStartsWhenOneEndsWithoutReportingTheEndTwice() = runTest {
        val m = episodeModel("e1")
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertEquals(
            listOf("begin e1 ms-e1 local=false at=0", "end 60000/60000 ended=true", "begin e2 ms-e2 local=false at=0"),
            reporter.events,
        )
        assertEquals("S1:E2 - Episode e2", m.ui.value.episodeTitle)
        m.dispose()
    }

    @Test
    fun theLastEpisodeEndingLeavesThePlayer() = runTest {
        val m = episodeModel("e3")
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 59_000)
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertEquals(1, fake.calls.count { it == "open" })
        assertEquals(listOf("begin e3 ms-e3 local=false at=7000", "end 60000/60000 ended=true", "flushed", "leave"), reporter.events)
        m.dispose()
    }

    @Test
    fun thePlayerStaysWhileTheNextEpisodeIsLookedUpAndThenPlaysIt() = runTest {
        val found = CompletableDeferred<List<BaseItemDto>>()
        val m = episodeModel("e1", episodes = { _, _ -> found.await() })
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        advanceTimeBy(20_000)
        assertFalse("leave" in reporter.events)
        assertTrue(m.ui.value.waitsForNext)
        assertEquals("end 60000/60000 ended=true", reporter.events.last()) // reported at once, not when the answer is there
        found.complete(series)
        runCurrent()
        assertEquals("S1:E2 - Episode e2", m.ui.value.episodeTitle)
        assertFalse(m.ui.value.waitsForNext)
        assertFalse("leave" in reporter.events)
        m.dispose()
    }

    @Test
    fun aLookupThatFindsNothingAfterTheEndLeavesThePlayer() = runTest {
        val found = CompletableDeferred<List<BaseItemDto>>()
        val m = episodeModel("e3", episodes = { _, _ -> found.await() })
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertFalse("leave" in reporter.events)
        found.complete(series)
        runCurrent()
        assertEquals("leave", reporter.events.last())
        m.dispose()
    }

    @Test
    fun aLookupThatFailedIsMadeAgainAtTheEnd() = runTest {
        var asked = 0
        val m = episodeModel("e1", episodes = { _, _ -> if (asked++ == 0) throw IOException("a hiccup") else series })
        runCurrent()
        assertNull(m.ui.value.next)
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertEquals(3, asked) // the first, the one at the end, and e2's own
        assertEquals("S1:E2 - Episode e2", m.ui.value.episodeTitle)
        assertFalse("leave" in reporter.events)
        m.dispose()
    }

    @Test
    fun aLookupThatFailsAgainAtTheEndLeavesThePlayer() = runTest {
        var asked = 0
        val m = episodeModel("e1", episodes = { _, _ -> asked++; throw IOException("offline") })
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertEquals(2, asked)
        assertEquals("leave", reporter.events.last())
        m.dispose()
    }

    @Test
    fun offlineTheEndOfTheLastDownloadedEpisodeLeavesThePlayer() = runTest {
        val m = model(resolver = episodeResolver, startId = "e1", offline = flowOf(true), episodes = { _, off -> if (off) listOf(series[0]) else series })
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertEquals("leave", reporter.events.last())
        m.dispose()
    }

    @Test
    fun theConnectionChangingAtTheEndWaitsForTheNewAnswer() = runTest {
        val offline = MutableStateFlow(false)
        val onDevice = CompletableDeferred<List<BaseItemDto>>()
        val m = model(resolver = episodeResolver, startId = "e1", offline = offline, episodes = { _, off -> if (off) onDevice.await() else series })
        runCurrent()
        assertEquals("e2", m.ui.value.next?.id)
        offline.value = true
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertEquals(1, fake.calls.count { it == "open" }) // not e2, which was the next only while the server was there
        onDevice.complete(listFor(offline = true))
        runCurrent()
        assertEquals("S2:E1 - Episode e3", m.ui.value.episodeTitle)
        m.dispose()
    }

    @Test
    fun aReplayWhileTheNextEpisodeIsLookedUpIsReportedAgainAndPlaysOn() = runTest {
        val found = CompletableDeferred<List<BaseItemDto>>()
        val m = episodeModel("e1", episodes = { _, _ -> found.await() })
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        m.togglePause()
        assertEquals(listOf("seekTo=0", "pause=false"), fake.calls.takeLast(2))
        play(PlayerStatus.Playing, positionMs = 0)
        runCurrent()
        // Played again from where the player is now, not from the first start position.
        assertEquals(listOf("begin e1 ms-e1 local=false at=0", "end 60000/60000 ended=true", "begin e1 ms-e1 local=false at=0"), reporter.events)
        assertFalse(m.ui.value.waitsForNext)
        found.complete(series)
        runCurrent()
        assertEquals(1, fake.calls.count { it == "open" }) // the answer doesn't take the replay away
        assertEquals("e2", m.ui.value.next?.id)
        m.dispose()
    }

    @Test
    fun anEndThatArrivesDuringASwitchIsTheOldEpisodesAndLeavesNothing() = runTest {
        val gate = CompletableDeferred<Unit>()
        val m = model(resolver = { id -> if (id == "e2") gate.await(); episodeResolver.resolve(id) }, startId = "e1", episodes = { _, _ -> series })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 59_900)
        runCurrent()
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertFalse("leave" in reporter.events)
        gate.complete(Unit)
        runCurrent()
        assertEquals("S1:E2 - Episode e2", m.ui.value.episodeTitle)
        assertFalse("leave" in reporter.events)
        m.dispose()
    }

    @Test
    fun aStreamThatWasCutShortDoesNotCloseThePlayer() = runTest {
        val cut = FakeVideoPlayer(endsWhenCutOff = true) // as mpv: a lost connection is an end to it
        val m = model(createPlayer = { cut })
        runCurrent()
        cut.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 12_000, durationMs = 58_000)
        runCurrent()
        assertFalse("leave" in reporter.events)
        assertFalse("stop" in cut.calls)
        assertEquals("end 12000/58000 ended=true", reporter.events.last())
        m.togglePause() // the user can go back in it
        assertEquals(listOf("seekTo=0", "pause=false"), cut.calls.takeLast(2))
        cut.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 0, durationMs = 58_000)
        runCurrent()
        cut.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 58_000, durationMs = 58_000)
        runCurrent()
        assertEquals("leave", reporter.events.last()) // its real end
        m.dispose()
    }

    @Test
    fun aCutOffStreamStaysWhileTheNextEpisodeIsNotKnown() = runTest {
        val cut = FakeVideoPlayer(endsWhenCutOff = true)
        val found = CompletableDeferred<List<BaseItemDto>>()
        val m = model(resolver = episodeResolver, createPlayer = { cut }, startId = "e1", episodes = { _, _ -> found.await() })
        runCurrent()
        cut.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 12_000, durationMs = 58_000)
        runCurrent()
        assertFalse(m.ui.value.waitsForNext)
        found.complete(series) // the connection is back: the user stays in the middle of e1
        runCurrent()
        assertEquals(1, cut.calls.count { it == "open" })
        assertFalse("leave" in reporter.events)
        m.dispose()
    }

    @Test
    fun aLookupIsMadeAgainAtEveryEndOfAnItemThatIsPlayedAgain() = runTest {
        var asked = 0
        val gate = CompletableDeferred<Unit>()
        val m = episodeModel("e1", episodes = { _, _ -> if (asked++ == 1) gate.await(); throw IOException("offline") })
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertEquals(2, asked)
        play(PlayerStatus.Playing, positionMs = 0) // replayed while it is asked again
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertFalse("leave" in reporter.events)
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertEquals(3, asked)
        assertEquals("leave", reporter.events.last())
        m.dispose()
    }

    @Test
    fun aPlayerThatIsDisposedWhileAReportIsWaitedForStopsAtOnce() = runTest {
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() })
        runCurrent()
        play(PlayerStatus.Error)
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 1_000) // it plays on by itself after the error
        runCurrent()
        assertFalse("stop" in fake.calls)
        m.dispose() // Android's Back
        assertEquals("stop", fake.calls.last())
        runCurrent()
        assertFalse(fake.released)
        sent.complete(Unit)
        runCurrent()
        assertTrue(fake.released)
    }

    @Test
    fun aDownloadThatEndsShortOfItsLengthClosesThePlayerUnlessItHasNoSound() = runTest {
        // Its declared length is too long (a subtitle track that goes on): it has no connection to lose.
        for (sound in listOf(true, false)) {
            val p = FakeVideoPlayer(endsWhenCutOff = true)
            reporter.events.clear()
            val m = model(resolver = { resolved.copy(source = PlaybackSource.Local("/d/m1.mkv")) }, createPlayer = { p })
            runCurrent()
            val tracks = if (sound) listOf(Track(1, null, "eng", "aac", selected = true, external = false)) else emptyList()
            p.state.value = PlayerState(status = PlayerStatus.Ended, positionMs = 40_000, durationMs = 58_000, audioTracks = tracks)
            runCurrent()
            assertEquals(sound, "leave" in reporter.events)
            m.dispose()
        }
    }

    @Test
    fun anEndRightAfterASeekIsReportedWhereTheSeekWent() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        runCurrent()
        m.seekTo(60_000)
        play(PlayerStatus.Ended, positionMs = 20_300) // mpv: the end is there before its position
        runCurrent()
        assertTrue("end 60000/60000 ended=true" in reporter.events, reporter.events.toString())
        assertEquals("leave", reporter.events.last())
        m.dispose()
    }

    @Test
    fun aFailedListKeepsThePreviousEpisodeThatIsDownloaded() = runTest {
        val m = episodeModel("e3", episodes = { _, _ -> throw SeriesListFailed(listOf(series[1], series[2]), IOException("a hiccup")) })
        runCurrent()
        assertEquals("e2", m.ui.value.previous?.id)
        assertNull(m.ui.value.next)
        m.dispose()
    }

    @Test
    fun theSleepTimerEndsWithThePlayerThatWasLeftAtTheEnd() = runTest {
        lateinit var m: PlayerModel
        m = model(leave = { m.dispose() }) // as the app: leaving disposes the player's model
        runCurrent()
        m.setSleepTimer(30)
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertFalse("exit" in reporter.events) // nothing plays that it would have to stop
        assertTrue(fake.released)
    }

    @Test
    fun theSleepTimerEndsTheWaitForTheNextEpisode() = runTest {
        val found = CompletableDeferred<List<BaseItemDto>>()
        val m = episodeModel("e1", episodes = { _, _ -> found.await() })
        runCurrent()
        m.setSleepTimer(30)
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        advanceTimeBy(30_000)
        runCurrent()
        found.complete(series)
        runCurrent()
        assertEquals(1, fake.calls.count { it == "open" })
        assertEquals("exit", reporter.events.last())
        assertFalse("leave" in reporter.events)
        m.dispose()
    }

    @Test
    fun theLockStaysOnWhenTheNextEpisodeStartsAndUnlockingShowsTheControls() = runTest {
        val m = episodeModel("e1")
        runCurrent()
        play(PlayerStatus.Playing)
        runCurrent()
        m.setLocked(true)
        advanceTimeBy(5_000)
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertEquals("S1:E2 - Episode e2", m.ui.value.episodeTitle)
        assertTrue(m.ui.value.locked)
        play(PlayerStatus.Playing)
        advanceTimeBy(5_000)
        assertFalse(m.ui.value.controlsVisible)
        m.setLocked(false)
        assertFalse(m.ui.value.locked)
        assertTrue(m.ui.value.controlsVisible)
        advanceTimeBy(3_100) // and they hide again as ever
        assertFalse(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun aSwitchThatFailsShowsTheError() = runTest {
        val m = model(
            resolver = { id -> if (id == "e2") throw IOException("gone") else resolved.copy(item = byId.getValue(id), mediaSourceId = "ms-$id") },
            episodes = { _, _ -> series }, startId = "e1",
        )
        runCurrent()
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        assertEquals("gone", m.ui.value.error)
        m.dispose()
    }

    @Test
    fun theSleepTimerStopsReportsAndExitsInThatOrder() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 12_000)
        runCurrent()
        m.setSleepTimer(30)
        runCurrent()
        assertEquals(testScheduler.currentTime + 30_000, m.ui.value.sleepDeadlineMs)
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals(false, m.ui.value.sleepExpired)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("stop"), fake.calls.filter { it == "stop" })
        assertEquals(listOf("end 12000/60000 ended=false", "flushed", "exit"), reporter.events.drop(1).filter { !it.startsWith("progress") })
        assertTrue(m.ui.value.sleepExpired)
        assertNull(m.ui.value.sleepDeadlineMs)
        m.dispose()
    }

    @Test
    fun whenTheAppCantExitThePlayerIsLeft() = runTest {
        val m = model(exitApp = { false })
        runCurrent()
        m.setSleepTimer(30)
        advanceTimeBy(30_000)
        runCurrent()
        assertTrue(m.ui.value.sleepExpired)
        m.dispose()
    }

    @Test
    fun cancellingTheSleepTimerKeepsPlaying() = runTest {
        val m = model()
        runCurrent()
        m.setSleepTimer(30)
        m.setSleepTimer(null)
        runCurrent()
        assertNull(m.ui.value.sleepDeadlineMs)
        advanceTimeBy(120_000)
        runCurrent()
        assertFalse("stop" in fake.calls)
        assertFalse("exit" in reporter.events)
        m.dispose()
    }

    @Test
    fun settingTheSleepTimerAgainRestartsIt() = runTest {
        val m = model()
        runCurrent()
        m.setSleepTimer(30)
        advanceTimeBy(20_000)
        m.setSleepTimer(60)
        advanceTimeBy(40_000) // 30 s after the first would have fired
        runCurrent()
        assertFalse("exit" in reporter.events)
        advanceTimeBy(20_000)
        runCurrent()
        assertTrue("exit" in reporter.events)
        m.dispose()
    }

    @Test
    fun theSleepTimerKeepsRunningWhilePausedAndAcrossAnEpisodeSwitch() = runTest {
        val m = episodeModel("e1")
        runCurrent()
        play(PlayerStatus.Paused, positionMs = 5_000)
        runCurrent()
        m.setSleepTimer(30)
        advanceTimeBy(10_000)
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        assertEquals(testScheduler.currentTime + 20_000, m.ui.value.sleepDeadlineMs)
        advanceTimeBy(20_000)
        runCurrent()
        assertTrue("exit" in reporter.events)
        m.dispose()
    }

    @Test
    fun anExpiredSleepTimerDoesNotAdvanceToTheNextEpisode() = runTest {
        val m = episodeModel("e1")
        runCurrent()
        m.setSleepTimer(30)
        advanceTimeBy(30_000)
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        runCurrent()
        assertEquals(1, fake.calls.count { it == "open" })
        m.dispose()
    }

    @Test
    fun closingThePlayerClearsTheSleepTimer() = runTest {
        val m = model()
        runCurrent()
        m.setSleepTimer(30)
        m.dispose()
        advanceTimeBy(60_000)
        runCurrent()
        assertFalse("exit" in reporter.events)
    }

    @Test
    fun theChosenSleepDurationIsKeptWhileItRuns() = runTest {
        val m = model()
        runCurrent()
        m.setSleepTimer(120)
        runCurrent()
        assertEquals(120, m.ui.value.sleepMinutes)
        m.setSleepTimer(null)
        runCurrent()
        assertNull(m.ui.value.sleepMinutes)
        m.dispose()
    }

    @Test
    fun settingTheTimerDuringTheStopWaitDoesNotCancelTheExit() = runTest {
        val gate = CompletableDeferred<Unit>()
        val m = model(afterStop = { gate.await(); reporter.events += "flushed" })
        runCurrent()
        m.setSleepTimer(30)
        advanceTimeBy(30_000)
        runCurrent() // waiting for the stop report
        m.setSleepTimer(60)
        gate.complete(Unit)
        runCurrent()
        assertTrue("exit" in reporter.events)
        m.dispose()
    }
}

private class FakeReporter : PlaybackReporting {
    val events = mutableListOf<String>()
    override fun begin(item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long, playMethod: PlayMethod, playSessionId: String?) {
        events += "begin ${item.id} $mediaSourceId local=$storeLocally at=$startPositionMs"
    }
    override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) {
        events += "progress $positionMs/$durationMs paused=$paused"
    }
    override fun end(positionMs: Long, durationMs: Long, ended: Boolean) {
        events += "end $positionMs/$durationMs ended=$ended"
    }
}

private class FakeWindowController : WindowController {
    override val isFullscreen = MutableStateFlow(false)
    override fun setFullscreen(fullscreen: Boolean) {
        isFullscreen.value = fullscreen
    }
}
