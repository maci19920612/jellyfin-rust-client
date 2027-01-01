package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.platform.MutablePlaybackHost
import dev.jellyfinrust.client.platform.PipWindow
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.RemoteCommand
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.testing.FakeVideoPlayer
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerModelSoundOnlyAndPipTest {
    private val fake = FakeVideoPlayer()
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
    private val e1 = episode("e1", number = 1, name = "One")
    private val e2 = episode("e2", number = 2, name = "Two")
    private val items = listOf(movie("m1", "Test Movie"), e1, e2).associateBy { it.id }
    private var left = 0

    private val pending = mutableListOf<Boolean>()
    private val host = MutablePlaybackHost(supportsSoundOnly = true, supportsPictureInPicture = true, onReportPending = { pending += it })
    private val autoPip = MutableStateFlow(true)
    private val commands = MutableSharedFlow<RemoteCommand>(extraBufferCapacity = 1)
    private var silent = false

    private fun TestScope.model(
        itemId: String = "m1",
        afterEpisode: AfterEpisode = AfterEpisode.PlayNext,
        resolveMs: Long = 0,
        reportMs: Long = 0,
        exitApp: () -> Boolean = { false },
    ): PlayerModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = dispatcher + SupervisorJob(backgroundScope.coroutineContext[Job])
        return PlayerModel(
            itemId = itemId,
            resolver = PlaybackResolver { id ->
                delay(resolveMs)
                val streams = if (silent) listOf(MediaStream(index = 0, type = "Video")) else listOf(MediaStream(index = 0, type = "Video"), MediaStream(index = 1, type = "Audio"))
                ResolvedPlayback(items.getValue(id), PlaybackSource.Remote("http://h/$id"), emptyList(), 0, "ms-$id", streams = streams)
            },
            createPlayer = { fake },
            reporter = reporter,
            context = context,
            io = dispatcher,
            episodes = { _, _ -> listOf(e1, e2) },
            afterEpisode = { afterEpisode },
            leave = { left++ },
            afterStop = { delay(reportMs) },
            exitApp = exitApp,
            sleepClock = { testScheduler.currentTime },
            sleepMinuteMs = 1_000,
            commands = commands,
            playbackHost = host,
            autoPictureInPicture = autoPip,
            posterUrl = { "http://img/${it.id}.jpg" },
        )
    }

    private fun TestScope.play(status: PlayerStatus, positionMs: Long = 10_000, durationMs: Long = 60_000, width: Int = 1920, height: Int = 1080) {
        fake.state.value = PlayerState(status = status, positionMs = positionMs, durationMs = durationMs, videoWidth = width, videoHeight = height)
        runCurrent()
    }

    private fun paused() = fake.calls.lastOrNull { it.startsWith("pause=") } == "pause=true"

    @Test
    fun soundOnlyNeitherPausesNorSeeksAndKeepsTheControls() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 25_000)
        fake.calls.clear()

        m.onAction(PlayerAction.ToggleSoundOnly)
        runCurrent()
        assertTrue(m.ui.value.soundOnly)
        assertEquals("http://img/m1.jpg", m.ui.value.posterUrl)
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(m.ui.value.controlsVisible)

        m.onAction(PlayerAction.ToggleSoundOnly)
        runCurrent()
        assertFalse(m.ui.value.soundOnly)
        assertEquals(listOf("soundOnly=true", "soundOnly=false"), fake.calls.toList())
        assertEquals(25_000, m.ui.value.player.positionMs)
        advanceTimeBy(5_000)
        runCurrent()
        assertFalse(m.ui.value.controlsVisible)
        m.dispose()
    }

    @Test
    fun soundOnlyStaysForTheNextEpisodeAndIsOffInANewPlayer() = runTest {
        val m = model("e1")
        runCurrent()
        play(PlayerStatus.Playing)
        m.setSoundOnly(true)
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        assertTrue(m.ui.value.soundOnly)
        assertEquals("http://img/e2.jpg", m.ui.value.posterUrl)
        assertFalse("soundOnly=false" in fake.calls)
        m.dispose()

        val again = model("e1")
        runCurrent()
        assertFalse(again.ui.value.soundOnly)
        again.dispose()
    }

    @Test
    fun soundOnlyPressedBeforeThePlayerExistsReachesIt() = runTest {
        val m = model(resolveMs = 1_000)
        m.onAction(PlayerAction.ToggleSoundOnly)
        assertTrue(fake.calls.isEmpty())
        advanceTimeBy(1_001)
        assertTrue(m.ui.value.soundOnly)
        assertTrue(fake.calls.indexOf("soundOnly=true") in 0 until fake.calls.indexOf("open"), "${fake.calls}")
        m.dispose()
    }

    @Test
    fun aFileWithoutSoundKeepsItsPicture() = runTest {
        val m = model("e1")
        runCurrent()
        play(PlayerStatus.Playing)
        m.setSoundOnly(true)
        silent = true
        m.onAction(PlayerAction.NextEpisode)
        runCurrent()
        assertFalse(m.ui.value.soundOnly)
        assertEquals("soundOnly=false", fake.calls.last { it.startsWith("soundOnly") })
        m.setSoundOnly(true)
        assertFalse(m.ui.value.soundOnly)
        m.dispose()
    }

    @Test
    fun withSoundOnlyTheSoundPlaysOnWhenTheAppIsLeftAlsoIntoTheNextEpisode() = runTest {
        val m = model("e1")
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 12_000)
        m.setSoundOnly(true)
        reports.clear()
        host.onAppVisible(false)
        runCurrent()
        assertFalse(paused())
        assertTrue(reports.isEmpty())

        play(PlayerStatus.Ended, positionMs = 60_000)
        assertEquals("http://h/e2", (fake.opened!!.first as PlaybackSource.Remote).url)
        assertFalse(paused())
        m.dispose()
    }

    @Test
    fun withoutSoundOnlyLeavingPausesAndReportsWhereAtOnce() = runTest {
        val m = model(reportMs = 500)
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 42_000)
        reports.clear()
        host.onAppVisible(false)
        assertTrue(paused())
        assertEquals(listOf("progress 42000 paused=true"), reports)
        assertEquals(listOf(true), pending)
        advanceTimeBy(501)
        assertEquals(listOf(true, false), pending, "the app may be suspended once the report is sent")
        assertEquals(0, left)

        // Back in the app it stays paused, where it was.
        play(PlayerStatus.Paused, positionMs = 42_000)
        host.onAppVisible(true)
        runCurrent()
        assertTrue(paused())
        m.dispose()
    }

    @Test
    fun whatIsStillLoadingWhenTheAppIsLeftOpensPaused() = runTest {
        val m = model("e1", resolveMs = 1_000)
        runCurrent()
        host.onAppVisible(false)
        advanceTimeBy(1_001)
        assertEquals(listOf("open", "pause=true"), fake.calls.takeLast(2))
        m.dispose()
    }

    @Test
    fun theNextEpisodeOpensPausedWhenTheAppIsLeftBetweenTheTwo() = runTest {
        val m = model("e1", resolveMs = 1_000)
        advanceTimeBy(1_001)
        play(PlayerStatus.Playing)
        play(PlayerStatus.Ended, positionMs = 60_000)
        host.onAppVisible(false)
        advanceTimeBy(1_001)
        assertEquals("http://h/e2", (fake.opened!!.first as PlaybackSource.Remote).url)
        assertTrue(paused())
        m.dispose()
    }

    @Test
    fun whatLoadsPlaysWhenTheAppIsBackBeforeThat() = runTest {
        val m = model(resolveMs = 1_000)
        runCurrent()
        host.onAppVisible(false)
        host.onAppVisible(true)
        advanceTimeBy(1_001)
        assertEquals("open", fake.calls.last())
        m.dispose()
    }

    @Test
    fun whatTheUserPlaysFromTheMediaControlsGoesOnWithTheAppAway() = runTest {
        val m = model("e1")
        runCurrent()
        play(PlayerStatus.Playing)
        host.onAppVisible(false)
        play(PlayerStatus.Paused)
        m.togglePause() // as the system's media controls do
        assertFalse(paused())
        play(PlayerStatus.Playing)
        play(PlayerStatus.Ended, positionMs = 60_000)
        assertEquals("http://h/e2", (fake.opened!!.first as PlaybackSource.Remote).url)
        assertFalse(paused())
        m.dispose()
    }

    @Test
    fun theWindowOpensByItselfOnlyWhileAVideoPlaysWithItsPicture() = runTest {
        val m = model("e1", afterEpisode = AfterEpisode.Ask)
        runCurrent()
        fun opens() = host.pipState.value.autoEnterEnabled
        assertFalse(opens())
        play(PlayerStatus.Playing, width = 1440, height = 1080)
        assertTrue(opens())
        assertTrue(host.pipState.value.isPlaying)
        assertEquals(1440 to 1080, host.pipState.value.run { videoWidth to videoHeight })
        m.setLocked(true)
        runCurrent()
        assertTrue(opens(), "the lock is about touches")

        autoPip.value = false
        runCurrent()
        assertFalse(opens())
        autoPip.value = true
        m.setSoundOnly(true)
        runCurrent()
        assertFalse(opens())
        m.setSoundOnly(false)
        play(PlayerStatus.Paused)
        assertFalse(opens())
        play(PlayerStatus.Playing)
        assertTrue(opens())
        play(PlayerStatus.Ended, positionMs = 60_000)
        assertEquals("e2", m.ui.value.asksForNext?.id)
        assertFalse(opens())
        m.dispose()
        assertFalse(opens())
    }

    @Test
    fun theButtonOpensTheWindowWithTheSettingOffToo() = runTest {
        autoPip.value = false
        var opened = 0
        host.enterPip = { opened++ }
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        m.onAction(PlayerAction.EnterPip)
        assertEquals(1, opened)
        m.setSoundOnly(true)
        m.onAction(PlayerAction.EnterPip)
        assertEquals(1, opened)
        m.dispose()
    }

    @Test
    fun theWindowsButtonPausesAndPlaysWithTheLockOn() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        m.setLocked(true)
        host.onPipModeChanged(true)
        runCurrent()
        assertTrue(m.ui.value.inPip)
        host.onPipPlayPause()
        assertTrue(paused())
        play(PlayerStatus.Paused)
        assertFalse(host.pipState.value.isPlaying)
        host.onPipPlayPause()
        assertFalse(paused())

        fake.calls.clear()
        host.onPipModeChanged(false) // opened again
        runCurrent()
        assertTrue(m.ui.value.locked)
        assertFalse(m.ui.value.inPip)
        assertTrue(fake.calls.isEmpty(), "nothing interrupts it: ${fake.calls}")
        m.dispose()
    }

    @Test
    fun turningTheScreenOffPausesInTheWindowToo() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 30_000)
        host.onPipModeChanged(true)
        runCurrent()
        reports.clear()
        host.onAppVisible(false)
        assertTrue(paused())
        assertEquals(listOf("progress 30000 paused=true"), reports)
        m.dispose()
    }

    @Test
    fun closingTheWindowStopsReportsAndLeavesThePlayer() = runTest {
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 55_000)
        host.onPipModeChanged(true)
        runCurrent()
        reports.clear()
        // In Android's order: the activity stops, then the window is said to be gone.
        host.onAppVisible(false)
        host.onPipModeChanged(false)
        host.onPipClosed()
        runCurrent()
        assertTrue("stop" in fake.calls)
        assertEquals(listOf("progress 55000 paused=true", "end 55000 ended=false"), reports)
        assertEquals(1, left)
        m.dispose()
    }

    @Test
    fun theWindowClosesWhenNothingFollows() = runTest {
        var closed = 0
        host.exitPip = { closed++ }
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        host.onPipModeChanged(true)
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        assertEquals(1, closed)
        assertEquals(1, left)
        m.dispose()
    }

    @Test
    fun theNextEpisodePlaysOnInTheWindow() = runTest {
        var closed = 0
        host.exitPip = { closed++ }
        val m = model("e1")
        runCurrent()
        play(PlayerStatus.Playing)
        host.onPipModeChanged(true)
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        assertEquals("http://h/e2", (fake.opened!!.first as PlaybackSource.Remote).url)
        assertFalse(paused())
        assertEquals(0, closed)
        m.dispose()
    }

    @Test
    fun theWindowsButtonAnswersTheQuestionWithPlay() = runTest {
        val m = model("e1", afterEpisode = AfterEpisode.Ask)
        runCurrent()
        play(PlayerStatus.Playing)
        host.onPipModeChanged(true)
        runCurrent()
        play(PlayerStatus.Ended, positionMs = 60_000)
        assertEquals("e2", m.ui.value.asksForNext?.id)
        assertFalse(host.pipState.value.isPlaying)
        host.onPipPlayPause()
        runCurrent()
        assertEquals(null, m.ui.value.asksForNext)
        assertEquals("http://h/e2", (fake.opened!!.first as PlaybackSource.Remote).url)
        m.dispose()
    }

    @Test
    fun theSleepTimerEndsPlaybackInTheWindow() = runTest {
        var exited = 0
        val m = model(exitApp = { exited++; true })
        runCurrent()
        play(PlayerStatus.Playing, positionMs = 20_000)
        val window = PipWindow(host, backgroundScope)
        window.onModeChanged(inPip = true, started = true)
        runCurrent()
        m.setSleepTimer(5)
        advanceTimeBy(6_000)
        runCurrent()
        assertEquals("end 20000 ended=false", reports.last())
        assertEquals(1, exited)
        m.dispose()
        window.onDisposed(remade = false) // the activity finishes, and Android says nothing of the window

        // The app is opened again in the same process.
        var movedBack = 0
        host.exitPip = { movedBack++ }
        PipWindow(host, backgroundScope).onStarted(inPip = false)
        val next = model()
        runCurrent()
        assertFalse(next.ui.value.inPip, "the next player has its controls")
        play(PlayerStatus.Playing)
        play(PlayerStatus.Ended, positionMs = 60_000)
        assertEquals(0, movedBack, "the app stays on screen")
        next.dispose()
    }

    @Test
    fun aStopFromAnotherDeviceClosesTheWindow() = runTest {
        var closed = 0
        host.exitPip = { closed++ }
        val m = model()
        runCurrent()
        play(PlayerStatus.Playing)
        host.onPipModeChanged(true)
        runCurrent()
        commands.emit(RemoteCommand.Stop)
        runCurrent()
        assertEquals(1, closed)
        assertEquals(1, left)
        m.dispose()
    }
}
