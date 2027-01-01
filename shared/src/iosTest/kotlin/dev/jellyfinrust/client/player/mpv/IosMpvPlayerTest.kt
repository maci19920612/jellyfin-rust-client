package dev.jellyfinrust.client.player.mpv

import dev.jellyfinrust.client.playback.ExternalSubtitle
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSThread
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.bind
import platform.posix.getenv
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.usleep
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** Plays the 2 s test clip on the simulator through the bundled libmpv, without sound and with no view. */
@OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)
class IosMpvPlayerTest {
    private val clip = getenv("JFR_TEST_CLIP")?.toKString() ?: error("JFR_TEST_CLIP isn't set")
    private var player: IosMpvPlayer? = null

    private val backgroundTime = RecordingBackgroundTime()

    private fun newPlayer() = IosMpvPlayer(iosMpvOptions(simulator = true), backgroundTime).also { player = it }

    @AfterTest
    fun release() {
        post(UIApplicationWillEnterForegroundNotification) // a test that failed in the background: a release there waits for the return
        player?.release()
    }

    private suspend fun IosMpvPlayer.awaitState(timeoutMs: Long = 10_000, predicate: (PlayerState) -> Boolean): PlayerState =
        withTimeout(timeoutMs) { state.first(predicate) }

    @Test
    fun playsToTheEnd() = runBlocking<Unit> {
        val p = newPlayer()
        p.open(PlaybackSource.Local(clip), emptyList(), 0)
        p.awaitState { it.status == PlayerStatus.Playing }
        val ended = p.awaitState { it.status == PlayerStatus.Ended }
        assertEquals(2_000.0, ended.durationMs.toDouble(), 100.0)
        assertEquals(64 to 36, ended.videoWidth to ended.videoHeight)
        assertEquals(1, ended.audioTracks.size)
    }

    @Test
    fun aSkipPastTheEndEnds() = runBlocking<Unit> {
        // Made as a seek to the end: a relative one there ends differently from version to version.
        val p = playing()
        p.seekBy(30_000)
        val ended = p.awaitState { it.status == PlayerStatus.Ended }
        assertTrue(ended.positionMs > 1_800, "position ${ended.positionMs}")
        // And it is no end any more once it plays again.
        p.seekTo(0)
        p.setPaused(false)
        p.awaitState { it.status == PlayerStatus.Playing && it.positionMs < 1_000 }
    }

    @Test
    fun startsAtTheGivenPositionPausesSeeksAndSetsTheVolume() = runBlocking<Unit> {
        val p = newPlayer()
        p.setPaused(true)
        p.open(PlaybackSource.Local(clip), emptyList(), 1_000)
        val paused = p.awaitState { it.status == PlayerStatus.Paused && it.positionMs >= 900 }
        assertTrue(paused.positionMs in 900..1_100, "position ${paused.positionMs}")
        p.seekTo(250)
        p.awaitState { it.positionMs in 200..300 }
        p.seekTo(1_000)
        p.awaitState { it.positionMs in 900..1_100 }
        p.seekBy(-10_000) // past the start: it stops there
        p.awaitState { it.positionMs == 0L }
        p.setVolume(40)
        p.awaitState { it.volume == 40 }
        p.setMuted(true)
        p.awaitState { it.muted }
    }

    @Test
    fun addsExternalSubtitlesAndSelectsThem() = runBlocking<Unit> {
        val srt = Path(NSTemporaryDirectory(), "7.srt") // named like a download's file: its stream index
        SystemFileSystem.sink(srt).buffered().use { it.writeString("1\n00:00:00,000 --> 00:00:02,000\nHello\n") }
        val p = newPlayer()
        p.setPaused(true)
        p.open(PlaybackSource.Local(clip), listOf(ExternalSubtitle(srt.toString(), "English (srt)", "eng", index = 7)), 0)
        val track = p.awaitState { it.subtitleTracks.isNotEmpty() }.subtitleTracks.single()
        assertEquals("English (srt)", track.title)
        assertEquals("eng", track.language)
        assertEquals(7, track.streamIndex)
        assertTrue(track.external && !track.selected, "external, and off at the start")
        p.selectSubtitle(track.id)
        p.awaitState { s -> s.subtitleTracks.any { it.selected } }
        p.selectSubtitle(null)
        p.awaitState { s -> s.subtitleTracks.none { it.selected } }
    }

    @Test
    fun missingFileIsAnErrorAndTheNextFileStillPlays() = runBlocking<Unit> {
        val p = newPlayer()
        p.open(PlaybackSource.Local("/does/not/exist.mkv"), emptyList(), 0)
        assertEquals("Couldn't play this file.", p.awaitState { it.status == PlayerStatus.Error }.error)
        p.open(PlaybackSource.Local(clip), emptyList(), 0)
        assertEquals(null, p.awaitState { it.status == PlayerStatus.Playing }.error)
    }

    @Test
    fun leavingTheAppPlaysOnWithoutThePictureWhichIsBackOnReturn() = runBlocking<Unit> {
        val p = newPlayer()
        p.open(PlaybackSource.Local(clip), emptyList(), 0)
        val left = p.awaitState { it.status == PlayerStatus.Playing && it.positionMs > 0 }
        assertTrue(p.videoTrackOn)
        post(UIApplicationDidEnterBackgroundNotification)
        try {
            withTimeout(2_000) { while (p.videoTrackOn) delay(10) } // no video is decoded from here on
            // The sound's clock runs on: the position moves, and nothing paused.
            p.awaitState(timeoutMs = 2_000) { it.status == PlayerStatus.Playing && it.positionMs > left.positionMs + 200 }
        } finally {
            post(UIApplicationWillEnterForegroundNotification)
        }
        withTimeout(2_000) { while (!p.videoTrackOn) delay(10) }
        assertTrue(p.state.value.status == PlayerStatus.Playing || p.state.value.status == PlayerStatus.Ended, "coming back neither pauses nor restarts")
        p.awaitState { it.status == PlayerStatus.Ended } // and it plays on to the end
    }

    @Test
    fun aPausedPlayerStaysPausedThroughTheBackgroundAndKeepsItsPlace() = runBlocking<Unit> {
        val p = newPlayer()
        p.setPaused(true)
        p.open(PlaybackSource.Local(clip), emptyList(), 1_000)
        p.awaitState { it.status == PlayerStatus.Paused && it.positionMs >= 900 }
        post(UIApplicationDidEnterBackgroundNotification)
        try {
            withTimeout(WAIT_MS) { while (p.videoTrackOn) delay(10) }
        } finally {
            post(UIApplicationWillEnterForegroundNotification)
        }
        withTimeout(WAIT_MS) { while (!p.videoTrackOn) delay(10) }
        // The picture is decoded again at the place it was left, which may take the player through other states for a moment:
        // it is waited for, and then the clip is given the time it would need to play to its end if it had started playing.
        val back = p.awaitState(timeoutMs = WAIT_MS) { it.status == PlayerStatus.Paused && it.positionMs in 900..1_100 }
        assertTrue(p.pauseOn, "still paused: ${back.status}")
        delay(1_500)
        val later = p.state.value
        assertTrue(p.pauseOn && later.status != PlayerStatus.Playing && later.status != PlayerStatus.Ended, "it never played: ${later.status}")
        assertTrue(later.positionMs in 900..1_100, "position ${later.positionMs}")
    }

    @Test
    fun pauseAndPlayWorkInTheBackground() = runBlocking<Unit> {
        // From the lock screen or a headset.
        val p = playing()
        post(UIApplicationDidEnterBackgroundNotification)
        try {
            p.setPaused(true)
            p.awaitState(timeoutMs = 1_000) { it.status == PlayerStatus.Paused }
            p.setPaused(false)
            p.awaitState(timeoutMs = 1_000) { it.status == PlayerStatus.Playing || it.status == PlayerStatus.Ended }
        } finally {
            post(UIApplicationWillEnterForegroundNotification)
        }
    }

    private fun post(name: String?, info: Map<Any?, *>? = null) =
        NSNotificationCenter.defaultCenter.postNotificationName(name, null, info)

    @Test
    fun aCallPauses() = runBlocking<Unit> {
        val p = playing()
        post(AVAudioSessionInterruptionNotification, mapOf(AVAudioSessionInterruptionTypeKey to NSNumber(unsignedInteger = AVAudioSessionInterruptionTypeBegan)))
        p.awaitState(timeoutMs = 1_000) { it.status == PlayerStatus.Paused }
    }

    @Test
    fun unpluggedHeadphonesPause() = runBlocking<Unit> {
        val p = playing()
        post(AVAudioSessionRouteChangeNotification, mapOf(AVAudioSessionRouteChangeReasonKey to NSNumber(unsignedInteger = AVAudioSessionRouteChangeReasonOldDeviceUnavailable)))
        p.awaitState(timeoutMs = 1_000) { it.status == PlayerStatus.Paused }
    }

    @Test
    fun theNextFileStartsInTheBackgroundWithoutItsPicture() = runBlocking<Unit> {
        // The episode ends while the app is away, and the next one follows.
        val p = playing()
        post(UIApplicationDidEnterBackgroundNotification)
        try {
            assertTrue("begin" !in backgroundTime.calls, "while it sounds, iOS keeps the app running by itself")
            p.awaitState { it.status == PlayerStatus.Ended }
            // At the end, before anyone asks for the next file: it may still be looked up.
            withTimeout(WAIT_MS) { while (backgroundTime.calls.lastOrNull() != "begin") delay(10) }
            p.stop()
            p.setPaused(false)
            p.open(PlaybackSource.Local(clip), emptyList(), 0)
            p.awaitState { it.status == PlayerStatus.Playing && it.positionMs > 0 }
            assertTrue(!p.videoTrackOn, "the new file's video is off too")
            // Held where it is: the clip is two seconds long, and what follows must not depend on being done before its end.
            p.setPaused(true)
            p.awaitState { it.status == PlayerStatus.Paused }
            assertTrue(!p.videoTrackOn, "and stays off")
            // The time is given back once the next file sounds.
            withTimeout(WAIT_MS) { while (backgroundTime.calls.lastOrNull() != "end") delay(10) }
        } finally {
            post(UIApplicationWillEnterForegroundNotification)
        }
        withTimeout(WAIT_MS) { while (!p.videoTrackOn) delay(10) }
        p.awaitState { it.videoWidth == 64 } // decoded again
        p.setPaused(false)
        p.awaitState { it.status == PlayerStatus.Ended } // and it plays on to its end with its picture
    }

    /** The user's setting skips the credits with the phone locked, and the next episode may still be looked up. */
    @Test
    fun anEndThatWasSkippedToInTheBackgroundAsksForTimeUntilTheNextFileIsThere() = runBlocking<Unit> {
        val p = playing()
        post(UIApplicationDidEnterBackgroundNotification)
        try {
            assertTrue("begin" !in backgroundTime.calls)
            p.pauseAtEnd()
            withTimeout(1_000) { while (backgroundTime.calls.lastOrNull() != "begin") delay(10) }
            p.awaitState { it.status == PlayerStatus.Paused }
            assertEquals("begin", backgroundTime.calls.last(), "until something follows")
            val ends = backgroundTime.ends
            p.stop()
            p.setPaused(false)
            assertEquals(ends, backgroundTime.ends, "not between the two files")
            p.open(PlaybackSource.Local(clip), emptyList(), 0)
            p.awaitState { it.status == PlayerStatus.Playing && it.positionMs > 0 }
            assertTrue(backgroundTime.ends > ends)
        } finally {
            post(UIApplicationWillEnterForegroundNotification)
        }
    }

    @Test
    fun goingBackFromASkippedEndGivesTheTimeBack() = runBlocking<Unit> {
        val p = playing()
        post(UIApplicationDidEnterBackgroundNotification)
        try {
            for (back in listOf<() -> Unit>({ p.setPaused(false) }, { p.seekTo(0) })) {
                p.pauseAtEnd()
                withTimeout(1_000) { while (backgroundTime.calls.lastOrNull() != "begin") delay(10) }
                back()
                withTimeout(1_000) { while (backgroundTime.calls.last() != "end") delay(10) }
            }
        } finally {
            post(UIApplicationWillEnterForegroundNotification)
        }
    }

    @Test
    fun anAppThatIsLeftAtASkippedEndAsksForTime() = runBlocking<Unit> {
        val p = playing()
        p.pauseAtEnd()
        p.awaitState { it.status == PlayerStatus.Paused }
        assertTrue("begin" !in backgroundTime.calls, "no time is asked for on screen")
        post(UIApplicationDidEnterBackgroundNotification)
        try {
            assertEquals("begin", backgroundTime.calls.last(), "before the notification returned")
        } finally {
            post(UIApplicationWillEnterForegroundNotification)
        }
        assertEquals("end", backgroundTime.calls.last())
    }

    @Test
    fun aFilePlayedAgainInTheBackgroundGivesTheTimeBack() = runBlocking<Unit> {
        val p = playing()
        post(UIApplicationDidEnterBackgroundNotification)
        try {
            p.awaitState { it.status == PlayerStatus.Ended }
            withTimeout(WAIT_MS) { while (backgroundTime.calls.lastOrNull() != "begin") delay(10) }
            p.setPaused(true) // held where the seek lands, so the clip doesn't end again meanwhile
            p.seekTo(0)
            withTimeout(WAIT_MS) { while (backgroundTime.calls.lastOrNull() != "end") delay(10) }
        } finally {
            post(UIApplicationWillEnterForegroundNotification)
        }
    }

    @Test
    fun anAppThatIsLeftAtTheEndOfAFileAsksForTime() = runBlocking<Unit> {
        val p = playing()
        p.awaitState { it.status == PlayerStatus.Ended }
        assertTrue("begin" !in backgroundTime.calls, "no time is asked for on screen")
        post(UIApplicationDidEnterBackgroundNotification)
        try {
            assertTrue("begin" in backgroundTime.calls, "before the notification returned")
        } finally {
            post(UIApplicationWillEnterForegroundNotification)
        }
        assertEquals("end", backgroundTime.calls.last())
    }

    @Test
    fun aFileOpenedOnScreenAfterTheBackgroundHasItsPicture() = runBlocking<Unit> {
        val p = playing()
        post(UIApplicationDidEnterBackgroundNotification)
        post(UIApplicationWillEnterForegroundNotification)
        p.open(PlaybackSource.Local(clip), emptyList(), 0)
        p.awaitState { it.status == PlayerStatus.Playing && it.videoWidth == 64 }
        assertTrue(p.videoTrackOn)
        assertTrue("begin" !in backgroundTime.calls, "no time is asked for on screen")
    }

    @Test
    fun aFileThatFailsInTheBackgroundGivesTheTimeBack() = runBlocking<Unit> {
        val p = playing()
        post(UIApplicationDidEnterBackgroundNotification)
        try {
            p.stop()
            p.open(PlaybackSource.Local("/does/not/exist.mkv"), emptyList(), 0)
            p.awaitState { it.status == PlayerStatus.Error }
            withTimeout(2_000) { while (backgroundTime.calls.takeLast(2) != listOf("begin", "end")) delay(10) }
        } finally {
            post(UIApplicationWillEnterForegroundNotification)
        }
    }

    @Test
    fun aPlayerClosedInTheBackgroundStopsAtOnceAndFreesItsPictureOnlyBackOnScreen() = runBlocking<Unit> {
        // The sleep timer ends playback with the phone locked: iOS ends an app that uses the GPU there.
        val p = playing()
        val view = MpvView(p.renderer)
        view.setFrame(CGRectMake(0.0, 0.0, 200.0, 100.0))
        view.layoutSubviews()
        val done = AtomicInt(0)
        post(UIApplicationDidEnterBackgroundNotification)
        val gpuWork = p.renderer.gpuWork
        val ends = backgroundTime.ends
        try {
            NSThread {
                p.release()
                done.store(1)
            }.start()
            // The sound's part is over at once: the audio session and the time held for the background are given back.
            withTimeout(3_000) { while (backgroundTime.ends == ends) delay(10) }
            delay(500)
            assertEquals(0, done.load(), "the release waits for the app to be back on screen")
            assertEquals(gpuWork, p.renderer.gpuWork, "nothing touched the GPU in the background")
            // The view's layout in the background (for the app switcher's picture) and a late call change nothing.
            view.setFrame(CGRectMake(0.0, 0.0, 100.0, 200.0))
            view.layoutSubviews()
            p.open(PlaybackSource.Local(clip), emptyList(), 0)
            assertEquals(gpuWork, p.renderer.gpuWork)
        } finally {
            post(UIApplicationWillEnterForegroundNotification)
        }
        withTimeout(3_000) { while (done.load() == 0) delay(10) }
        assertEquals(gpuWork + 1, p.renderer.gpuWork, "freed in one go, and nothing drawn for a player that is gone")
        view.detach()
    }

    @Test
    fun aPlayerClosedOnScreenIsGoneAtOnce() = runBlocking<Unit> {
        val p = playing()
        val took = measureTime { p.release() }
        assertTrue(took < 3.seconds, "closing took $took")
    }

    @Test
    fun aPlayerMadeWhileAnotherWaitsToBeFreedPlays() = runBlocking<Unit> {
        // Back in the app after the sleep timer: the old player is freed on this return, while a new one starts.
        val old = playing()
        val done = AtomicInt(0)
        post(UIApplicationDidEnterBackgroundNotification)
        val ends = backgroundTime.ends
        try {
            NSThread {
                old.release()
                done.store(1)
            }.start()
            withTimeout(3_000) { while (backgroundTime.ends == ends) delay(10) }
            assertEquals(0, done.load())
        } finally {
            post(UIApplicationWillEnterForegroundNotification)
        }
        val new = newPlayer()
        new.open(PlaybackSource.Local(clip), emptyList(), 0)
        new.awaitState { it.status == PlayerStatus.Playing && it.videoWidth == 64 }
        withTimeout(3_000) { while (done.load() == 0) delay(10) }
        new.awaitState { it.status == PlayerStatus.Ended } // it plays on after the old one is gone
    }

    @Test
    fun aClosingPlayerLeavesTheSoundToTheOneThatReplacedIt() {
        val calls = mutableListOf<Boolean>()
        val users = AudioUsers { calls += it }
        val old = Any()
        val new = Any()
        users.add(old)
        users.add(new)
        users.add(new) // playing again after a pause
        users.remove(old)
        assertEquals(listOf(true, true, true), calls, "still in use")
        users.remove(new)
        users.remove(new)
        assertEquals(listOf(true, true, true, false), calls)
    }

    private companion object {
        /** For what the player does by itself within a moment: long enough for a busy simulator. */
        const val WAIT_MS = 10_000L
    }

    private suspend fun playing(): IosMpvPlayer = newPlayer().also { p ->
        p.open(PlaybackSource.Local(clip), emptyList(), 0)
        p.awaitState { it.status == PlayerStatus.Playing }
    }

    @Test
    fun releaseIsIdempotentAndLaterCallsAreIgnored() = runBlocking<Unit> {
        val p = newPlayer()
        p.open(PlaybackSource.Local(clip), emptyList(), 0)
        p.awaitState { it.status == PlayerStatus.Playing }
        p.release()
        p.release()
        p.setPaused(true)
        p.open(PlaybackSource.Local(clip), emptyList(), 0)
    }

    @Test
    fun closingDoesntWaitForAServerThatNeverAnswers() {
        val server = SilentServer()
        try {
            val p = newPlayer()
            p.open(PlaybackSource.Remote("http://127.0.0.1:${server.port}/Videos/1/stream"), emptyList(), 0)
            usleep(500_000u) // mpv is waiting for the answer
            p.setPaused(true)
            val took = measureTime { p.release() }
            assertTrue(took < 3.seconds, "closing took $took")
        } finally {
            server.close()
        }
    }

    @Test
    fun closingAtAnyMomentOfTheStartIsSafe() {
        for (wait in 0..20) {
            val p = IosMpvPlayer(iosMpvOptions(simulator = true))
            p.open(PlaybackSource.Local(clip), emptyList(), 0)
            p.seekTo(500)
            usleep((wait * 10_000).toUInt())
            p.release()
        }
    }
}

private class RecordingBackgroundTime : BackgroundTime {
    private val lock = platform.Foundation.NSLock()
    private val recorded = mutableListOf<String>()
    val calls: List<String> get() = locked { recorded.toList() }
    val ends: Int get() = calls.count { it == "end" }
    override fun begin() = locked { recorded += "begin" }
    override fun end() = locked { recorded += "end" }

    private fun <T> locked(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}

/** Takes connections and never says anything. */
@OptIn(ExperimentalForeignApi::class)
private class SilentServer {
    private val socket = socket(AF_INET, SOCK_STREAM, 0)
    val port: Int = memScoped {
        val address = alloc<sockaddr_in>()
        address.sin_len = sizeOf<sockaddr_in>().toUByte()
        address.sin_family = AF_INET.toUByte()
        address.sin_addr.s_addr = 0x0100007Fu // 127.0.0.1
        check(bind(socket, address.ptr.reinterpret(), sizeOf<sockaddr_in>().toUInt()) == 0)
        check(listen(socket, 8) == 0)
        val size = alloc<UIntVar>().apply { value = sizeOf<sockaddr_in>().toUInt() }
        check(getsockname(socket, address.ptr.reinterpret(), size.ptr) == 0)
        val p = address.sin_port.toInt()
        ((p and 0xff) shl 8) or (p shr 8)
    }

    fun close() {
        platform.posix.close(socket)
    }
}
