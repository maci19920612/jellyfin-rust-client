package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.platform.FullscreenState
import dev.jellyfinrust.client.playback.NowPlayingStatus
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.RemoteCommand
import dev.jellyfinrust.client.playback.TakenOver
import dev.jellyfinrust.client.playback.TakenOverBy
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.testing.FakeMediaControls
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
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

/** The setting for the end of an episode, in the player. Nothing here has a screen, so all of it holds in the background too. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerModelAfterEpisodeTest {
    private val fake = FakeVideoPlayer().apply { stopState = PlayerState(status = PlayerStatus.Idle, positionMs = 60_000, durationMs = 60_000) }
    private val controls = FakeMediaControls()
    private val reports = mutableListOf<String>()
    private val reporter = object : PlaybackReporting {
        override fun begin(item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long, playMethod: PlayMethod, playSessionId: String?) {
            reports += "begin ${item.id}"
        }
        override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) = Unit
        override fun end(positionMs: Long, durationMs: Long, ended: Boolean) {
            reports += "end $positionMs ended=$ended"
        }
    }
    private val series = listOf(episode("e1", number = 1, name = "One"), episode("e2", number = 2, name = "Two"), episode("e3", number = 3, name = "Three"))
    private val items = (series + movie("m1", "Test Movie")).associateBy { it.id }
    private val window = FullscreenState()
    private var setting = AfterEpisode.Ask
    private var left = 0
    private var exits = 0
    private var onScreen = true

    /** What other devices ask this one for. */
    private val commands = MutableSharedFlow<RemoteCommand>()

    private val taken = mutableListOf<TakenOver>()

    private fun TestScope.model(
        startId: String = "e1",
        resolver: PlaybackResolver = PlaybackResolver { id -> ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") },
        player: FakeVideoPlayer = fake,
        afterStop: suspend () -> Unit = {},
        offline: Flow<Boolean> = flowOf(false),
        clock: () -> Long = { testScheduler.currentTime },
        episodes: suspend (BaseItemDto, Boolean) -> List<BaseItemDto> = { _, _ -> series },
    ): PlayerModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return PlayerModel(
            startId, resolver, { player }, reporter, context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job]), io = dispatcher,
            episodes = episodes, offline = offline, sleepClock = clock, sleepMinuteMs = 1_000, afterStop = afterStop,
            exitApp = { exits++; true }, onScreen = { onScreen }, mediaControls = controls, leave = { left++ }, afterEpisode = { setting }, window = window, commands = commands, onTakenOver = { taken += it },
        ).also { runCurrent() }
    }

    private fun TestScope.play(status: PlayerStatus, positionMs: Long = 0, player: FakeVideoPlayer = fake) {
        player.state.value = PlayerState(status = status, positionMs = positionMs, durationMs = 60_000)
        runCurrent()
    }

    private fun TestScope.playToTheEnd() {
        play(PlayerStatus.Playing, 59_000)
        play(PlayerStatus.Ended, 60_000)
    }

    private fun opens() = fake.calls.count { it == "open" }

    @Test
    fun askStopsAtTheEndAndAsksForTheNextEpisode() = runTest {
        val m = model()
        playToTheEnd()
        assertEquals("e2", m.ui.value.asksForNext?.id)
        assertEquals("stop", fake.calls.last())
        advanceTimeBy(3_600_000) // nobody answers: nothing starts by itself
        runCurrent()
        assertEquals(1, opens())
        assertEquals(0, left)
        assertEquals("e2", m.ui.value.asksForNext?.id)
        assertEquals(listOf("begin e1", "end 60000 ended=true"), reports)
        m.dispose()
        assertEquals(2, reports.size)
    }

    @Test
    fun yesPlaysTheNextEpisodeAndItIsAskedAgainAtItsEnd() = runTest {
        val m = model()
        playToTheEnd()
        m.playAskedFor()
        assertNull(m.ui.value.asksForNext) // the player is back at once, and with it the picture that keeps the screen on
        m.playAskedFor() // a second press does nothing
        runCurrent()
        assertEquals(2, opens())
        assertEquals("begin e2", reports.last())
        playToTheEnd()
        assertEquals("e3", m.ui.value.asksForNext?.id)
        m.playAskedFor()
        runCurrent()
        playToTheEnd()
        assertNull(m.ui.value.asksForNext) // the last one: nothing to ask
        assertEquals(1, left)
        m.dispose()
    }

    @Test
    fun noClosesThePlayerWithoutASecondReport() = runTest {
        val m = model()
        playToTheEnd()
        m.close()
        m.dispose()
        runCurrent()
        assertEquals(listOf("begin e1", "end 60000 ended=true"), reports)
        assertEquals(1, opens())
        assertTrue(fake.released)
    }

    @Test
    fun fullscreenStaysForTheQuestionAndTheNextEpisodeUntilNoClosesThePlayer() = runTest {
        val m = model()
        m.onAction(PlayerAction.ToggleFullscreen)
        playToTheEnd()
        assertEquals("e2", m.ui.value.asksForNext?.id)
        assertTrue(window.isFullscreen.value) // a phone doesn't turn for the question
        m.playAskedFor()
        runCurrent()
        assertTrue(window.isFullscreen.value) // nor for the next episode
        playToTheEnd()
        assertEquals("e3", m.ui.value.asksForNext?.id)
        assertTrue(window.isFullscreen.value)
        m.close() // no
        assertFalse(window.isFullscreen.value)
        m.dispose()
    }

    @Test
    fun theControlsGoAwayWithTheQuestionOnceTheReportIsSentAndComeBackWithTheNextEpisode() = runTest {
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() })
        playToTheEnd()
        assertEquals(0, controls.closed) // in the background they keep the app alive until the server has the report
        assertEquals(NowPlayingStatus.Paused, controls.shown.last().status)
        val before = fake.calls.size
        for (command in listOf(RemoteCommand.Play, RemoteCommand.TogglePause, RemoteCommand.Next, RemoteCommand.SeekTo(0))) controls.send(command)
        runCurrent()
        assertEquals(before, fake.calls.size) // deaf: only the question goes on from here
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, controls.closed)
        assertEquals("e2", m.ui.value.asksForNext?.id)
        m.playAskedFor()
        runCurrent()
        assertEquals(2, controls.opened)
        play(PlayerStatus.Playing, 1_000)
        assertEquals(NowPlayingStatus.Playing, controls.shown.last().status)
        assertEquals("S1:E2 · Two", controls.shown.last().title)
        m.dispose()
    }

    @Test
    fun theControlsAreBackWithTheAnswerBeforeTheNextEpisodeHasLoaded() = runTest {
        val loaded = CompletableDeferred<Unit>()
        val m = model(resolver = { id ->
            if (id == "e2") loaded.await()
            ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id")
        })
        playToTheEnd()
        assertEquals(1, controls.closed)
        m.playAskedFor()
        assertEquals(2, controls.opened) // Android lets the app start the service that needs only while it is on screen
        runCurrent()
        loaded.complete(Unit)
        runCurrent()
        assertEquals(2, controls.opened)
        assertEquals("S1:E2 · Two", controls.shown.last().title)
        m.dispose()
        assertEquals(2, controls.closed)
    }

    @Test
    fun theControlsStayWhileTheEpisodeToAskAboutIsLookedUp() = runTest {
        val found = CompletableDeferred<List<BaseItemDto>>()
        val m = model(episodes = { _, _ -> found.await() })
        playToTheEnd()
        assertTrue(m.ui.value.waitsForNext)
        assertNull(m.ui.value.asksForNext)
        assertEquals(NowPlayingStatus.Loading, controls.shown.last().status) // in the background the answer would not come without them
        assertEquals(0, controls.closed)
        found.complete(series)
        runCurrent()
        assertEquals("e2", m.ui.value.asksForNext?.id)
        assertFalse(m.ui.value.waitsForNext)
        assertEquals(1, controls.closed)
        assertEquals(1, opens())
        m.dispose()
    }

    @Test
    fun aFailedLookupIsMadeAgainBeforeAsking() = runTest {
        var asked = 0
        val m = model(episodes = { _, _ -> if (asked++ == 0) error("offline") else series })
        playToTheEnd()
        assertEquals(2, asked)
        assertEquals("e2", m.ui.value.asksForNext?.id)
        m.dispose()
    }

    @Test
    fun withNothingToAskAboutThePlayerIsLeft() = runTest {
        for ((start, episodes) in listOf<Pair<String, suspend (BaseItemDto, Boolean) -> List<BaseItemDto>>>(
            "e3" to { _, _ -> series },
            "m1" to { _, _ -> series },
            "e1" to { _, _ -> error("offline") },
        )) {
            left = 0
            val m = model(start, episodes = episodes)
            playToTheEnd()
            assertEquals(1, left, start)
            assertNull(m.ui.value.asksForNext)
            m.dispose()
            runCurrent()
        }
    }

    @Test
    fun theQuestionStaysWhenTheConnectionChanges() = runTest {
        val offline = MutableStateFlow(false)
        val m = model(offline = offline, episodes = { _, off -> if (off) series.take(1) else series })
        playToTheEnd()
        offline.value = true
        runCurrent()
        assertEquals("e2", m.ui.value.asksForNext?.id)
        assertEquals(0, left)
        offline.value = false
        runCurrent()
        assertEquals(1, opens())
        m.dispose()
    }

    @Test
    fun aNextEpisodeThatCannotBeLoadedShowsItsErrorInPlaceOfTheQuestion() = runTest {
        val m = model(resolver = { id -> if (id == "e2") error("gone") else ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") })
        playToTheEnd()
        m.playAskedFor()
        runCurrent()
        assertNull(m.ui.value.asksForNext)
        assertEquals("gone", m.ui.value.error)
        assertEquals(controls.opened, controls.closed)
        m.dispose()
    }

    @Test
    fun theSleepTimerRunsOnDuringTheQuestionAndIntoTheNextEpisode() = runTest {
        val m = model()
        m.setSleepTimer(30)
        playToTheEnd()
        advanceTimeBy(10_000)
        m.playAskedFor()
        runCurrent()
        play(PlayerStatus.Playing, 1_000)
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(1, exits)
        assertEquals(1_000, reports.last().substringAfter("end ").substringBefore(' ').toLong())
        m.dispose()
    }

    @Test
    fun theSleepTimerThatRunsOutDuringTheQuestionExitsTheApp() = runTest {
        val m = model()
        m.setSleepTimer(30)
        playToTheEnd()
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals(0, exits)
        assertEquals("e2", m.ui.value.asksForNext?.id)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, exits)
        assertTrue(m.ui.value.sleepExpired)
        assertNull(m.ui.value.sleepDeadlineMs)
        assertEquals("e2", m.ui.value.asksForNext?.id) // the player doesn't show again on its way out
        m.playAskedFor() // too late
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, opens())
        assertEquals(1, controls.opened)
        assertEquals(1, controls.closed)
        assertEquals(listOf("begin e1", "end 60000 ended=true"), reports) // the end was reported once, before the question
        m.dispose()
    }

    @Test
    fun theSleepTimerDuringTheQuestionWaitsForTheStopReport() = runTest {
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() })
        m.setSleepTimer(30)
        playToTheEnd()
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(0, exits)
        assertEquals(0, controls.closed) // they keep the app alive until the server has the report
        m.playAskedFor() // the timer has run out: nothing plays any more
        runCurrent()
        assertEquals(1, opens())
        assertEquals("e2", m.ui.value.asksForNext?.id)
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, exits)
        assertEquals(1, controls.closed)
        assertEquals(1, controls.opened)
        m.dispose()
    }

    @Test
    fun aSleepTimerNoticedLateDuringTheQuestionLeavesThePlayerButNotTheApp() = runTest {
        var suspendedMs = 0L // the wall clock went on, the app's own waits didn't
        val m = model(clock = { testScheduler.currentTime + suspendedMs })
        m.setSleepTimer(30)
        playToTheEnd()
        suspendedMs = 8 * 3_600_000L
        advanceTimeBy(SleepTimer.CHECK_MS) // the user has opened the app again
        runCurrent()
        assertEquals(1, left)
        assertEquals(0, exits)
        assertFalse(m.ui.value.sleepExpired) // the screen would leave once more, and close the one below
        assertEquals("e2", m.ui.value.asksForNext?.id)
        m.playAskedFor()
        runCurrent()
        assertEquals(1, opens())
        assertEquals(controls.opened, controls.closed)
        m.dispose()
    }

    @Test
    fun aSleepTimerNoticedLateWhilePausedLeavesThePlayerButNotTheApp() = runTest {
        var suspendedMs = 0L
        val m = model(clock = { testScheduler.currentTime + suspendedMs })
        play(PlayerStatus.Paused, 20_000)
        m.setSleepTimer(30)
        suspendedMs = 8 * 3_600_000L
        advanceTimeBy(SleepTimer.CHECK_MS)
        runCurrent()
        assertEquals(1, left)
        assertEquals(0, exits)
        assertEquals("end 20000 ended=false", reports.last())
        assertEquals("stop", fake.calls.last())
        assertEquals(controls.opened, controls.closed)
        m.dispose()
    }

    @Test
    fun aSleepTimerNoticedLateWithTheAppNotOnScreenExitsTheApp() = runTest {
        for (paused in listOf(false, true)) { // the question, or a paused episode
            var suspendedMs = 0L
            exits = 0
            onScreen = false // the screen turned off, and the device slept
            val player = FakeVideoPlayer()
            val m = model(player = player, clock = { testScheduler.currentTime + suspendedMs })
            m.setSleepTimer(30)
            play(if (paused) PlayerStatus.Paused else PlayerStatus.Ended, 60_000, player)
            suspendedMs = 60_000L
            advanceTimeBy(SleepTimer.CHECK_MS)
            runCurrent()
            assertEquals("stop", player.calls.last())
            assertEquals(0, exits) // the user may just be opening the app
            advanceTimeBy(3_000)
            runCurrent()
            assertEquals(1, exits)
            assertEquals(0, left)
            m.dispose()
        }
    }

    @Test
    fun anAppThatComesOnScreenJustAfterALateSleepTimerIsNotClosed() = runTest {
        var suspendedMs = 0L
        onScreen = false
        val m = model(clock = { testScheduler.currentTime + suspendedMs })
        m.setSleepTimer(30)
        playToTheEnd()
        suspendedMs = 8 * 3_600_000L
        advanceTimeBy(SleepTimer.CHECK_MS) // the timer runs before the activity is started
        runCurrent()
        assertEquals(0, left)
        onScreen = true
        advanceTimeBy(200)
        runCurrent()
        assertEquals(1, left)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(0, exits)
        assertEquals(1, opens())
        m.dispose()
    }

    @Test
    fun anAppThatComesOnScreenWhileALateSleepTimerWaitsForTheStopReportIsNotClosed() = runTest {
        var suspendedMs = 0L
        onScreen = false
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() }, clock = { testScheduler.currentTime + suspendedMs })
        play(PlayerStatus.Paused, 20_000)
        m.setSleepTimer(30)
        suspendedMs = 8 * 3_600_000L
        advanceTimeBy(SleepTimer.CHECK_MS + 3_000)
        runCurrent()
        onScreen = true
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, left)
        assertEquals(0, exits)
        m.dispose()
    }

    @Test
    fun anOverdueSleepTimerIsDroppedWhenThePausedEpisodeIsPlayedAgain() = runTest {
        val ways = listOf<(PlayerModel) -> Unit>(
            { it.togglePause() },
            { controls.send(RemoteCommand.Play) },
            { it.onAction(PlayerAction.NextEpisode) },
        )
        for (resume in ways) {
            var suspendedMs = 0L
            val player = FakeVideoPlayer()
            val m = model(player = player, clock = { testScheduler.currentTime + suspendedMs })
            m.setSleepTimer(30)
            play(PlayerStatus.Paused, 20_000, player)
            suspendedMs = 8 * 3_600_000L
            resume(m) // before the timer has looked at the clock again
            runCurrent()
            assertNull(m.ui.value.sleepDeadlineMs)
            play(PlayerStatus.Playing, 21_000, player)
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(0, left)
            assertEquals(0, exits)
            m.dispose()
        }
    }

    @Test
    fun aSleepTimerThatIsNotDueGoesOnWhenThePausedEpisodeIsPlayedAgain() = runTest {
        val m = model()
        m.setSleepTimer(30)
        play(PlayerStatus.Paused, 20_000)
        advanceTimeBy(10_000)
        m.togglePause()
        play(PlayerStatus.Playing, 21_000)
        assertEquals(30_000, m.ui.value.sleepDeadlineMs)
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(1, exits)
        m.dispose()
    }

    @Test
    fun theSleepTimerGoesOnWhenTheNextEpisodePlaysByItself() = runTest {
        setting = AfterEpisode.PlayNext
        val m = model()
        m.setSleepTimer(30)
        advanceTimeBy(10_000)
        playToTheEnd()
        assertEquals("begin e2", reports.last())
        play(PlayerStatus.Playing, 1_000)
        assertEquals(30_000, m.ui.value.sleepDeadlineMs)
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(1, exits)
        assertEquals("end 1000 ended=false", reports.last())
        m.dispose()
    }

    @Test
    fun theSleepTimerGoesOnWhenTheUserChangesTheEpisode() = runTest {
        val m = model()
        m.setSleepTimer(30)
        play(PlayerStatus.Playing, 5_000)
        advanceTimeBy(5_000)
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        play(PlayerStatus.Playing, 2_000)
        assertEquals("begin e2", reports.last())
        advanceTimeBy(5_000)
        m.onAction(PlayerAction.PreviousEpisode)
        runCurrent()
        play(PlayerStatus.Playing, 3_000)
        assertEquals("begin e1", reports.last())
        assertEquals(30_000, m.ui.value.sleepDeadlineMs)
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(1, exits)
        assertEquals("end 3000 ended=false", reports.last())
        m.dispose()
    }

    @Test
    fun aSleepTimerThatRanOutWhileTheAppWasSuspendedDoesNotEndTheNextEpisode() = runTest {
        var suspendedMs = 0L // the wall clock went on, the app's own waits didn't
        val m = model(clock = { testScheduler.currentTime + suspendedMs })
        m.setSleepTimer(30)
        playToTheEnd()
        suspendedMs = 8 * 3_600_000L
        m.playAskedFor() // before the timer has looked at the clock again
        runCurrent()
        play(PlayerStatus.Playing, 1_000)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(0, exits)
        assertEquals("begin e2", reports.last())
        m.dispose()
    }

    @Test
    fun exitLeavesAtTheEndOfAnEpisodeThatHasANext() = runTest {
        setting = AfterEpisode.Exit
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() })
        assertEquals("e2", m.ui.value.next?.id)
        playToTheEnd()
        assertEquals(1, left)
        assertEquals(1, opens())
        assertEquals("stop", fake.calls.last())
        assertEquals(0, controls.closed) // as when nothing follows
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, controls.closed)
        assertEquals(listOf("begin e1", "end 60000 ended=true"), reports)
        m.dispose()
    }

    @Test
    fun aLockedPlayerIsLeftAtTheEndToo() = runTest {
        setting = AfterEpisode.Exit
        val m = model()
        m.setLocked(true)
        playToTheEnd()
        assertEquals(1, left)
        assertEquals(1, opens())
        m.dispose()
    }

    @Test
    fun exitDoesNotWaitForTheNextEpisodesLookup() = runTest {
        setting = AfterEpisode.Exit
        val m = model(episodes = { _, _ -> CompletableDeferred<List<BaseItemDto>>().await() })
        playToTheEnd()
        assertEquals(1, left)
        m.dispose()
    }

    @Test
    fun aStreamThatWasCutShortIsNeitherClosedNorAskedAbout() = runTest {
        for (choice in listOf(AfterEpisode.Exit, AfterEpisode.Ask)) {
            setting = choice
            val cut = FakeVideoPlayer(endsWhenCutOff = true)
            val m = model(player = cut)
            play(PlayerStatus.Ended, 12_000, cut)
            assertEquals(0, left)
            assertNull(m.ui.value.asksForNext)
            assertFalse("stop" in cut.calls) // the user can go on where it stopped
            m.dispose()
        }
    }

    @Test
    fun theSettingIsReadWhenTheEpisodeEnds() = runTest {
        setting = AfterEpisode.PlayNext
        val m = model()
        playToTheEnd()
        assertEquals("begin e2", reports.last())
        setting = AfterEpisode.Ask
        playToTheEnd()
        assertEquals("e3", m.ui.value.asksForNext?.id)
        m.dispose()
    }

    private suspend fun TestScope.fromAnotherDevice(command: RemoteCommand) {
        commands.emit(command)
        runCurrent()
    }

    @Test
    fun aStopFromAnotherDeviceTakesTheQuestionAway() = runTest {
        val m = model()
        playToTheEnd()
        for (command in listOf(RemoteCommand.Pause, RemoteCommand.Play, RemoteCommand.TogglePause, RemoteCommand.Next)) fromAnotherDevice(command)
        assertEquals("e2", m.ui.value.asksForNext?.id) // nothing plays that they could be meant for
        assertEquals(0, left)
        fromAnotherDevice(RemoteCommand.Stop)
        assertEquals(1, left)
        m.playAskedFor()
        runCurrent()
        assertEquals(1, opens())
        assertEquals(listOf("begin e1", "end 60000 ended=true"), reports)
        m.dispose()
    }

    @Test
    fun aTakeoverDuringTheQuestionOrWithASleepTimerNamesTheEpisode() = runTest {
        val by = TakenOverBy("TV", "Web")
        val m = model()
        m.setSleepTimer(30)
        playToTheEnd()
        assertEquals("e2", m.ui.value.asksForNext?.id)
        fromAnotherDevice(RemoteCommand.TakenOver(by))
        assertEquals(listOf(TakenOver(shortTitle(items.getValue("e1")), by)), taken)
        assertEquals(1, left)
        advanceTimeBy(60_000)
        assertEquals(0, exits)
        m.dispose()
    }

    @Test
    fun aStopWhileTheNextEpisodeIsLookedUpStartsNothingMore() = runTest {
        setting = AfterEpisode.PlayNext
        val answer = CompletableDeferred<List<BaseItemDto>>()
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() }, episodes = { _, _ -> answer.await() })
        playToTheEnd()
        assertTrue(m.ui.value.waitsForNext)
        fromAnotherDevice(RemoteCommand.Stop)
        answer.complete(series) // the lookup is done while the stop report is still on its way
        runCurrent()
        assertEquals(1, opens())
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, left)
        m.dispose()
    }

    @Test
    fun aStopFromAnotherDeviceEndsTheSleepTimerAndTheAppStays() = runTest {
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() })
        play(PlayerStatus.Playing, 1_000)
        m.setLocked(true) // the lock is about the screen only
        m.setSleepTimer(30)
        runCurrent()
        fromAnotherDevice(RemoteCommand.Stop)
        assertNull(m.ui.value.sleepDeadlineMs)
        assertEquals(0, controls.closed) // on Android they keep the app alive until the report is sent
        assertEquals(NowPlayingStatus.Paused, controls.shown.last().status)
        advanceTimeBy(60_000)
        assertEquals(0, exits)
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, controls.closed)
        assertEquals(1, left)
        assertEquals(0, exits)
        m.dispose()
    }

    @Test
    fun aStopWhileTheSleepTimerEndsTheAppDoesNotKeepItOpen() = runTest {
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() })
        play(PlayerStatus.Playing, 1_000)
        m.setSleepTimer(1)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals("end 1000 ended=false", reports.last())
        fromAnotherDevice(RemoteCommand.Stop)
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, exits)
        assertEquals(0, left)
        m.dispose()
    }
}
