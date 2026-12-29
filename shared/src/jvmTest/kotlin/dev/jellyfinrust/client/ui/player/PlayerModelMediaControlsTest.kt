package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.playback.Artwork
import dev.jellyfinrust.client.playback.NowPlayingStatus
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.RemoteCommand
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.testing.FakeMediaControls
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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

/** The player and the system's media controls: what they are shown, and what their commands do. Nothing here has a screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerModelMediaControlsTest {
    private val fake = FakeVideoPlayer()
    private val controls = FakeMediaControls()
    private val reports = mutableListOf<String>()
    private val reporter = object : PlaybackReporting {
        override fun begin(item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean, startPositionMs: Long, playMethod: PlayMethod, playSessionId: String?) {
            reports += "begin ${item.id}"
        }
        override fun progress(positionMs: Long, durationMs: Long, paused: Boolean) {
            reports += "progress $positionMs paused=$paused"
        }
        override fun end(positionMs: Long, durationMs: Long, ended: Boolean) {
            reports += "end $positionMs ended=$ended"
        }
    }
    private val film = movie("m1", "Test Movie")
    private val series = listOf(episode("e1", number = 1, name = "One"), episode("e2", number = 2, name = "Two"), episode("e3", number = 3, name = "Three"))
    private val items = (series + film).associateBy { it.id }
    private var left = 0

    private fun TestScope.model(
        startId: String = "m1",
        resolver: PlaybackResolver = PlaybackResolver { id -> ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") },
        artwork: suspend (BaseItemDto) -> Artwork? = { null },
        exitApp: () -> Boolean = { false },
        afterStop: suspend () -> Unit = {},
        episodes: suspend (BaseItemDto, Boolean) -> List<BaseItemDto> = { _, _ -> series },
    ): PlayerModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job])
        return PlayerModel(
            startId, resolver, { fake }, reporter, context = context, io = dispatcher, episodes = episodes,
            sleepClock = { testScheduler.currentTime }, sleepMinuteMs = 1_000, afterStop = afterStop, exitApp = exitApp,
            mediaControls = controls, artwork = artwork, leave = { left++ },
        )
    }

    private fun TestScope.play(status: PlayerStatus, positionMs: Long = 0, durationMs: Long = 60_000) {
        fake.state.value = PlayerState(status = status, positionMs = positionMs, durationMs = durationMs)
        runCurrent()
    }

    @Test
    fun theControlsOpenWithThePlayerAndShowNothingBeforeAnItemIsKnown() = runTest {
        val gate = CompletableDeferred<Unit>()
        val m = model(resolver = { gate.await(); error("never") })
        assertEquals(1, controls.opened) // at once: the app is on screen now, and may not be when the item has loaded
        runCurrent()
        assertTrue(controls.shown.isEmpty())
        m.dispose()
    }

    @Test
    fun aPlayerThatFindsNothingToPlayTakesTheControlsAway() = runTest {
        val m = model(resolver = { error("gone") })
        runCurrent()
        assertEquals("gone", m.ui.value.error)
        assertTrue(controls.shown.isEmpty())
        assertEquals(1, controls.closed) // at once, not when the screen is left: they would keep an app in the background alive for nothing
        m.dispose()
        assertEquals(1, controls.closed)
    }

    @Test
    fun aDeviceWithoutAPlayerTakesTheControlsAway() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val m = PlayerModel(
            "m1", { id -> ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") }, { null }, reporter,
            context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job]), io = dispatcher, mediaControls = controls,
        )
        runCurrent()
        assertEquals(PlayerModel.UNSUPPORTED, m.ui.value.error)
        assertEquals(1, controls.closed)
        m.dispose()
    }

    @Test
    fun aFilmIsShownLoadingThenPlaying() = runTest {
        val m = model()
        runCurrent()
        assertEquals("Test Movie", controls.shown.last().title)
        assertNull(controls.shown.last().subtitle)
        assertEquals(NowPlayingStatus.Loading, controls.shown.last().status)
        play(PlayerStatus.Playing, positionMs = 1_000)
        val now = controls.shown.last()
        assertEquals(NowPlayingStatus.Playing, now.status)
        assertEquals(1_000, now.positionMs)
        assertEquals(60_000, now.durationMs)
        assertFalse(now.hasPrevious || now.hasNext)
        m.dispose()
    }

    @Test
    fun anEpisodeIsShownUnderItsSeriesWithItsNeighbours() = runTest {
        val m = model("e2")
        runCurrent()
        play(PlayerStatus.Playing)
        val now = controls.shown.last()
        assertEquals("S1:E2 · Two", now.title)
        assertEquals("Series s1", now.subtitle)
        assertTrue(now.hasPrevious && now.hasNext)
        m.dispose()
    }

    @Test
    fun aPositionThatPlaysOnIsNotShownAgainButASeekIs() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 1_000)
        val before = controls.shown.size
        repeat(20) {
            advanceTimeBy(500)
            play(PlayerStatus.Playing, positionMs = 1_500 + it * 500L)
        }
        assertEquals(before, controls.shown.size)
        m.seekTo(40_000)
        runCurrent()
        assertEquals(40_000, controls.shown.last().positionMs) // where the seek is going, as the seek bar shows
        m.dispose()
    }

    @Test
    fun aPauseOnScreenIsShown() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 5_000)
        play(PlayerStatus.Paused, positionMs = 5_200)
        assertEquals(NowPlayingStatus.Paused, controls.shown.last().status)
        m.dispose()
    }

    @Test
    fun thePictureFollowsWhenItHasLoaded() = runTest {
        val picture = Artwork(byteArrayOf(1, 2, 3))
        val gate = CompletableDeferred<Unit>()
        val asked = mutableListOf<String>()
        val m = model(artwork = { asked += it.id; gate.await(); picture })
        runCurrent()
        play(PlayerStatus.Playing)
        assertNull(controls.shown.last().artwork)
        gate.complete(Unit)
        runCurrent()
        assertEquals(picture, controls.shown.last().artwork)
        assertEquals(listOf("m1"), asked)
        m.dispose()
    }

    @Test
    fun anItemWithoutAPictureIsShownWithoutOne() = runTest {
        val m = model(artwork = { null })
        runCurrent()
        play(PlayerStatus.Playing)
        assertNull(controls.shown.last().artwork)
        m.dispose()
    }

    @Test
    fun pauseAndPlayFromTheControlsPauseAndPlayThePlayerAndAreReported() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 5_000)
        controls.send(RemoteCommand.Pause)
        assertEquals("pause=true", fake.calls.last())
        play(PlayerStatus.Paused, positionMs = 5_000)
        assertEquals(NowPlayingStatus.Paused, m.ui.value.player.status.let { controls.shown.last().status })
        assertEquals("progress 5000 paused=true", reports.last()) // the server hears of it as of a pause on screen
        controls.send(RemoteCommand.Pause) // already paused: nothing
        assertEquals("pause=true", fake.calls.last())
        controls.send(RemoteCommand.Play)
        assertEquals("pause=false", fake.calls.last())
        play(PlayerStatus.Playing, positionMs = 5_000)
        assertEquals(PlayerStatus.Playing, m.ui.value.player.status) // the screen's button follows
        controls.send(RemoteCommand.TogglePause)
        assertEquals("pause=true", fake.calls.last())
        m.dispose()
    }

    @Test
    fun seeksFromTheControlsSeekThePlayer() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 5_000)
        controls.send(RemoteCommand.SeekTo(30_000))
        assertEquals("seekTo=30000", fake.calls.last())
        runCurrent()
        assertEquals(30_000, m.ui.value.player.positionMs) // the screen's seek bar shows it too
        controls.send(RemoteCommand.SeekBy(-10_000))
        assertEquals("seekBy=-10000", fake.calls.last())
        m.dispose()
    }

    @Test
    fun nextAndPreviousFromTheControlsChangeTheEpisode() = runTest {
        val m = model("e2")
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 5_000)
        controls.send(RemoteCommand.Next)
        runCurrent()
        assertEquals(PlaybackSource.Remote("http://h/e3"), fake.opened?.first)
        assertEquals("S1:E3 · Three", controls.shown.last().title)
        assertEquals(listOf("begin e2", "end 5000 ended=false", "begin e3"), reports)
        play(PlayerStatus.Playing, positionMs = 100)
        controls.send(RemoteCommand.Previous)
        runCurrent()
        assertEquals(PlaybackSource.Remote("http://h/e2"), fake.opened?.first)
        m.dispose()
    }

    @Test
    fun theNextEpisodeFollowsTheEndWithoutAPauseInBetween() = runTest {
        val m = model("e1")
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 59_000)
        val before = controls.shown.size
        play(PlayerStatus.Ended, positionMs = 60_000)
        // Nothing drew a frame or touched the screen: the model alone went on.
        assertEquals(PlaybackSource.Remote("http://h/e2"), fake.opened?.first)
        assertEquals(listOf("begin e1", "end 60000 ended=true", "begin e2"), reports)
        val since = controls.shown.drop(before)
        assertTrue(since.none { it.status == NowPlayingStatus.Paused }, since.toString()) // a pause would let the system stop the app
        assertEquals("S1:E2 · Two", since.last().title)
        assertEquals(NowPlayingStatus.Loading, since.last().status)
        play(PlayerStatus.Playing, positionMs = 0)
        assertEquals(NowPlayingStatus.Playing, controls.shown.last().status)
        assertEquals(0, controls.shown.last().positionMs)
        m.dispose()
    }

    @Test
    fun theEndOfTheLastItemLeavesThePlayerAndKeepsTheControlsUntilTheStopReportIsSent() = runTest {
        val sent = CompletableDeferred<Unit>()
        val m = model("e3", afterStop = { sent.await() })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 59_000)
        play(PlayerStatus.Ended, positionMs = 60_000)
        // No screen did this: when the app is opened again the player is closed already.
        assertEquals(1, left)
        assertEquals("end 60000 ended=true", reports.last())
        assertEquals("stop", fake.calls.last())
        // In the background they are what keeps the app alive while the report is on its way.
        assertEquals(0, controls.closed)
        assertEquals(NowPlayingStatus.Paused, controls.shown.last().status)
        val before = controls.shown.size
        controls.send(RemoteCommand.Play) // deaf meanwhile
        assertEquals("stop", fake.calls.last())
        m.dispose() // what leaving does; the wait goes on without the player
        runCurrent()
        assertEquals(0, controls.closed)
        assertEquals(before, controls.shown.size)
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, controls.closed)
        assertEquals(1, controls.opened)
        assertEquals(2, reports.size) // one end
    }

    @Test
    fun theControlsSayThatItGoesOnWhileTheNextEpisodeIsLookedUp() = runTest {
        val found = CompletableDeferred<List<BaseItemDto>>()
        val m = model("e1", episodes = { _, _ -> found.await() })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 59_000)
        play(PlayerStatus.Ended, positionMs = 60_000)
        assertEquals(NowPlayingStatus.Loading, controls.shown.last().status) // "paused" or "ended" would let the system stop the app before the answer
        assertEquals(0, controls.closed)
        assertEquals(0, left)
        found.complete(series)
        runCurrent()
        assertEquals("S1:E2 · Two", controls.shown.last().title)
        assertEquals(NowPlayingStatus.Loading, controls.shown.last().status)
        assertEquals(0, left)
        m.dispose()
    }

    @Test
    fun progressIsReportedWithoutAScreen() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 1_000)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("progress 1000 paused=false", reports.last())
        m.dispose()
    }

    @Test
    fun aPhoneCallIsShownLoadingAndReportedAsAPauseUntilTheSoundIsBack() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        // Another app takes the sound for a moment: the player stays set to play, and stands still.
        fake.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 21_000, durationMs = 60_000, waitsForSound = true)
        runCurrent()
        assertEquals(NowPlayingStatus.Loading, controls.shown.last().status) // not "playing", which the system would count on; not "paused", which would let it stop the app
        assertEquals(21_000, controls.shown.last().positionMs)
        assertEquals("progress 21000 paused=true", reports.last())
        assertEquals(PlayerStatus.Playing, m.ui.value.player.status) // the screen shows what it did before
        val during = reports.size
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(during, reports.size, "nothing says it plays while it doesn't")
        play(PlayerStatus.Playing, positionMs = 21_000)
        assertEquals(NowPlayingStatus.Playing, controls.shown.last().status)
        assertEquals("progress 21000 paused=false", reports.last())
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(during + 2, reports.size) // and the usual reports go on
        m.dispose()
    }

    @Test
    fun aPauseDuringAPhoneCallIsReportedOnce() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        fake.state.value = PlayerState(status = PlayerStatus.Playing, positionMs = 20_000, durationMs = 60_000, waitsForSound = true)
        runCurrent()
        val before = reports.size
        play(PlayerStatus.Paused, positionMs = 20_000)
        assertEquals(listOf("progress 20000 paused=true"), reports.drop(before))
        assertEquals(NowPlayingStatus.Paused, controls.shown.last().status)
        m.dispose()
    }

    @Test
    fun aStopFromTheSystemEndsPlaybackReportsItAndLeavesThePlayer() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        controls.send(RemoteCommand.Stop)
        assertEquals("stop", fake.calls.last())
        assertEquals("end 20000 ended=false", reports.last())
        assertEquals(1, left)
        runCurrent()
        assertEquals(1, controls.closed)
        m.dispose()
        assertEquals(1, controls.closed) // once
    }

    @Test
    fun aStopFromTheSystemKeepsTheControlsPausedUntilTheStopReportIsSent() = runTest {
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        controls.send(RemoteCommand.Stop)
        runCurrent()
        // They are what keeps the app alive after it was swiped away: gone only when the server has the position.
        assertEquals(0, controls.closed)
        assertEquals(NowPlayingStatus.Paused, controls.shown.last().status)
        val before = controls.shown.size
        controls.send(RemoteCommand.Play) // deaf meanwhile
        play(PlayerStatus.Idle)
        assertEquals("stop", fake.calls.last())
        assertEquals(before, controls.shown.size)
        m.dispose() // the screen is left at once; the wait goes on without it
        runCurrent()
        assertEquals(0, controls.closed)
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, controls.closed)
    }

    @Test
    fun closingThePlayerTakesTheControlsAwayAndNothingIsShownAfter() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        m.close()
        assertEquals(1, controls.closed)
        val before = controls.shown.size
        play(PlayerStatus.Idle)
        controls.send(RemoteCommand.Play) // a late press does nothing
        assertEquals(before, controls.shown.size)
        assertEquals("stop", fake.calls.last())
        assertEquals(0, left) // the screen's own close leaves by itself
        m.dispose()
    }

    @Test
    fun disposingAPlayerThatWasNeverClosedTakesTheControlsAway() = runTest {
        val m = model()
        runCurrent()
        m.dispose()
        assertEquals(1, controls.closed)
    }

    @Test
    fun theSleepTimerEndsPlaybackInTheControlsToo() = runTest {
        val m = model("e1")
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        m.setSleepTimer(30)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals("stop", fake.calls.last())
        assertEquals("end 20000 ended=false", reports.last())
        assertEquals(1, controls.closed)
        m.dispose()
    }

    @Test
    fun theSleepTimerKeepsTheControlsPausedUntilTheStopReportIsSent() = runTest {
        val sent = CompletableDeferred<Unit>()
        var exits = 0
        val m = model("e1", afterStop = { sent.await() }, exitApp = { exits++; true })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        m.setSleepTimer(30)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals("stop", fake.calls.last())
        assertEquals("end 20000 ended=false", reports.last())
        // The screen may be off: the controls are what keeps the app alive and on the network until the server has the position.
        assertEquals(0, controls.closed)
        assertEquals(NowPlayingStatus.Paused, controls.shown.last().status)
        // Where they had counted to by themselves, not back where they were last told: that was 20 s again when the
        // screen's controls hid 3 s in (this player stands still), 27 s before the timer.
        assertEquals(47_000, controls.shown.last().positionMs)
        assertEquals(0, exits)
        assertFalse(m.ui.value.sleepExpired)
        val before = controls.shown.size
        controls.send(RemoteCommand.Play) // deaf meanwhile
        play(PlayerStatus.Idle)
        assertEquals("stop", fake.calls.last())
        assertEquals(before, controls.shown.size)
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, controls.closed)
        assertEquals(1, exits) // after the controls are gone
        assertTrue(m.ui.value.sleepExpired)
        m.dispose()
        assertEquals(1, controls.closed) // once
        assertEquals(1, controls.opened)
    }

    @Test
    fun theSleepTimersControlsWaitForTheStopReportWhenThePlayerIsLeftMeanwhile() = runTest {
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        m.setSleepTimer(30)
        advanceTimeBy(30_000)
        runCurrent()
        m.dispose() // the user is back and leaves the player; the wait goes on without it
        runCurrent()
        assertEquals(0, controls.closed)
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, controls.closed)
    }

    @Test
    fun theSleepTimerWaitsForControlsThatAFailureLeftWaitingBeforeTheAppExits() = runTest {
        val sent = CompletableDeferred<Unit>()
        var waits = 0
        var exits = 0
        // Only the failure's report is on its way: whoever asks after it finds nothing to wait for.
        val m = model(afterStop = { if (waits++ == 0) sent.await() }, exitApp = { exits++; true })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        m.setSleepTimer(30)
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "x")
        runCurrent()
        assertEquals(0, controls.closed)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(0, controls.closed)
        assertEquals(0, exits) // not while the controls, on Android a service, are still there
        assertFalse(m.ui.value.sleepExpired)
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, controls.closed)
        assertEquals(1, exits)
        assertTrue(m.ui.value.sleepExpired)
        m.dispose()
        assertEquals(1, controls.closed)
        assertEquals(1, controls.opened)
    }

    @Test
    fun aFailureKeepsTheControlsPausedUntilTheLastStopReportIsSent() = runTest {
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "x")
        runCurrent()
        assertEquals(0, controls.closed) // in the background they are what keeps the app alive while the report is on its way
        assertEquals(NowPlayingStatus.Paused, controls.shown.last().status)
        assertEquals(20_000, controls.shown.last().positionMs)
        val before = controls.shown.size
        val calls = fake.calls.size
        controls.send(RemoteCommand.Play) // deaf meanwhile
        controls.send(RemoteCommand.Stop)
        runCurrent()
        assertEquals(before, controls.shown.size)
        assertEquals(calls, fake.calls.size)
        assertEquals(0, left)
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, controls.closed)
        m.dispose()
        assertEquals(1, controls.closed)
    }

    @Test
    fun controlsThatWaitForAStopReportMakeWayWhenSomethingIsStartedAgain() = runTest {
        var down = false
        val sent = CompletableDeferred<Unit>()
        val m = model(
            resolver = { id -> if (down) error("no server") else ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") },
            afterStop = { sent.await() },
        )
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        down = true
        m.selectSubtitle(-1)
        runCurrent()
        assertEquals("no server", m.ui.value.error)
        assertEquals(0, controls.closed)
        down = false
        m.selectSubtitle(-1) // the user is back before the report is through, and asks again
        runCurrent()
        assertEquals(1, controls.closed) // the old ones first: one playback is shown at a time
        assertEquals(2, controls.opened)
        assertEquals(NowPlayingStatus.Loading, controls.shown.last().status)
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, controls.closed) // the wait that is over closes nothing of the new ones
        play(PlayerStatus.Playing, positionMs = 20_500)
        assertEquals(NowPlayingStatus.Playing, controls.shown.last().status)
        m.dispose()
        assertEquals(2, controls.closed)
    }

    @Test
    fun closingThePlayerOnScreenLeavesControlsThatWaitForAStopReportToTheirWait() = runTest {
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "x")
        runCurrent()
        m.close()
        m.dispose()
        runCurrent()
        assertEquals(0, controls.closed)
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, controls.closed)
        assertEquals(1, controls.opened)
    }

    @Test
    fun aPlaybackErrorTakesTheControlsAwayAndStaysOnScreen() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "x")
        runCurrent()
        // Nothing can play from the controls: a paused item there would keep the app alive with a play button that does nothing.
        assertEquals(1, controls.closed)
        assertEquals("x", m.ui.value.error)
        val before = controls.shown.size
        controls.send(RemoteCommand.Play)
        runCurrent()
        assertEquals(before, controls.shown.size)
        assertEquals("x", m.ui.value.error) // still there when the user comes back
        m.dispose()
        assertEquals(1, controls.closed)
    }

    @Test
    fun aPlaybackErrorIsReportedAtOnceAndOnlyOnce() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "x")
        runCurrent()
        // In the background nobody may come back to close the player before the app is gone: the server hears of the end now.
        assertEquals(listOf("begin m1", "end 20000 ended=false"), reports)
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "y") // the player says it again
        runCurrent()
        m.close()
        m.dispose()
        assertEquals(listOf("begin m1", "end 20000 ended=false"), reports)
    }

    @Test
    fun aPlaybackErrorBeforeAnythingPlayedIsReportedAtTheResumePoint() = runTest {
        val m = model(resolver = { id -> ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 7_000, "ms-$id") })
        runCurrent()
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "x")
        runCurrent()
        assertEquals(listOf("begin m1", "end 7000 ended=false"), reports) // not at 0: the server's position doesn't move back
        m.dispose()
        assertEquals(2, reports.size)
    }

    @Test
    fun aPlaybackErrorKeepsTheControlsUntilItsStopReportIsSent() = runTest {
        val sent = CompletableDeferred<Unit>()
        val m = model(afterStop = { sent.await() })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "x")
        runCurrent()
        assertEquals("end 20000 ended=false", reports.last())
        assertEquals(0, controls.closed)
        sent.complete(Unit)
        runCurrent()
        assertEquals(1, controls.closed)
        m.dispose()
    }

    @Test
    fun reportingBeginsAgainWhenSomethingIsStartedAfterAPlaybackError() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "x")
        runCurrent()
        assertEquals(1, controls.closed)
        m.selectSubtitle(-1) // the user is back, and asks for the stream again on the player screen
        runCurrent()
        assertEquals(2, controls.opened)
        assertEquals(listOf("begin m1", "end 20000 ended=false", "begin m1"), reports) // no second end for the one that failed
        play(PlayerStatus.Playing, positionMs = 20_500)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("progress 20500 paused=false", reports.last())
        m.close()
        assertEquals("end 20500 ended=false", reports.last())
        m.dispose()
        assertEquals(listOf("begin m1", "end 20000 ended=false", "begin m1", "progress 20500 paused=false", "end 20500 ended=false"), reports)
    }

    @Test
    fun aPlayerThatPlaysOnByItselfAfterAnErrorIsReportedAgain() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "x")
        runCurrent()
        assertEquals(1, controls.closed)
        play(PlayerStatus.Playing, positionMs = 21_000)
        assertEquals(listOf("begin m1", "end 20000 ended=false", "begin m1"), reports)
        assertEquals(2, controls.opened) // the controls are back with it
        assertEquals(21_000, controls.shown.last().positionMs)
        // The failure is over: the controls say that it plays, and the error is off the playing picture.
        assertEquals(NowPlayingStatus.Playing, controls.shown.last().status)
        assertNull(m.ui.value.error)
        m.close()
        m.dispose()
        assertEquals("end 21000 ended=false", reports.last())
        assertEquals(4, reports.size)
    }

    @Test
    fun aDirectPlayThatCannotBeDecodedKeepsTheControlsWhileItsTranscodeStarts() = runTest {
        var asked = 0
        val again = CompletableDeferred<Unit>()
        val m = model(resolver = { id ->
            if (asked++ > 0) again.await() // the transcode that is asked for after the failure
            ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id")
        })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        fake.state.value = PlayerState(status = PlayerStatus.Error, error = "x", decodeFailure = true)
        runCurrent()
        // No failure to the user: it plays on by itself, so the controls (and with them the app in the background) stay.
        assertEquals(2, asked)
        assertNull(m.ui.value.error)
        assertEquals(0, controls.closed)
        assertEquals(NowPlayingStatus.Loading, controls.shown.last().status)
        assertEquals(listOf("begin m1", "end 20000 ended=false"), reports)
        again.complete(Unit)
        runCurrent()
        assertEquals(0, controls.closed)
        assertEquals(1, controls.opened)
        assertEquals(NowPlayingStatus.Loading, controls.shown.last().status)
        assertEquals(listOf("begin m1", "end 20000 ended=false", "begin m1"), reports)
        play(PlayerStatus.Playing, positionMs = 20_000)
        assertEquals(NowPlayingStatus.Playing, controls.shown.last().status)
        m.dispose()
        assertEquals(1, controls.closed)
    }

    @Test
    fun aNextEpisodeThatCannotBeLoadedTakesTheControlsAway() = runTest {
        val m = model("e1", resolver = { id -> if (id == "e2") error("no server") else ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 59_000)
        play(PlayerStatus.Ended, positionMs = 60_000) // in the background: the model goes on to the next episode by itself
        assertEquals("no server", m.ui.value.error)
        assertEquals(1, controls.closed)
        val before = controls.shown.size
        controls.send(RemoteCommand.Play)
        runCurrent()
        assertEquals(before, controls.shown.size)
        assertEquals("no server", m.ui.value.error)
        m.dispose()
        assertEquals(1, controls.closed)
    }

    @Test
    fun aRestartedStreamThatCannotBeLoadedTakesTheControlsAway() = runTest {
        var down = false
        val m = model(resolver = { id -> if (down) error("no server") else ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        down = true
        m.selectSubtitle(-1) // a subtitle that isn't loaded: the stream is asked for again
        runCurrent()
        assertEquals("no server", m.ui.value.error)
        assertEquals(1, controls.closed)
        m.dispose()
    }

    @Test
    fun theControlsComeBackWhenSomethingIsStartedFromTheScreenAfterAFailure() = runTest {
        var down = false
        val m = model(resolver = { id -> if (down) error("no server") else ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        down = true
        m.selectSubtitle(-1)
        runCurrent()
        assertEquals(1, controls.closed)
        assertEquals(1, controls.opened)
        down = false
        m.selectSubtitle(-1) // the user is back, and asks again on the player screen
        runCurrent()
        assertNull(m.ui.value.error)
        assertEquals(2, controls.opened)
        assertEquals("Test Movie", controls.shown.last().title)
        assertEquals(NowPlayingStatus.Loading, controls.shown.last().status)
        play(PlayerStatus.Playing, positionMs = 20_500) // the new stream's first word
        assertEquals(NowPlayingStatus.Playing, controls.shown.last().status)
        controls.send(RemoteCommand.Pause)
        assertEquals("pause=true", fake.calls.last())
        m.dispose()
        assertEquals(2, controls.closed)
    }

    @Test
    fun aClosedPlayerDoesNotBringTheControlsBack() = runTest {
        val gate = CompletableDeferred<Unit>()
        val m = model("e1", resolver = { id -> if (id == "e2") gate.await(); ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id") })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 5_000)
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        m.close() // while the next episode is still being asked for
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, controls.opened)
        assertEquals(1, controls.closed)
        m.dispose()
    }
}
