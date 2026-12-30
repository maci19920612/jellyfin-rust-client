package dev.jellyfinrust.client.playback

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class ServerCommandsTest {
    private fun playstate(command: String, more: String = "") = """{"MessageType":"Playstate","MessageId":"x","Data":{"Command":"$command","ControllingUserId":"u1"$more}}"""

    @Test
    fun jellyfinsCommandsAreThePlayersOwn() {
        assertEquals(RemoteCommand.Stop, playstateCommand(playstate("Stop")))
        assertEquals(RemoteCommand.Pause, playstateCommand(playstate("Pause")))
        assertEquals(RemoteCommand.Play, playstateCommand(playstate("Unpause")))
        assertEquals(RemoteCommand.TogglePause, playstateCommand(playstate("PlayPause")))
        assertEquals(RemoteCommand.Next, playstateCommand(playstate("NextTrack")))
        assertEquals(RemoteCommand.Previous, playstateCommand(playstate("PreviousTrack")))
        assertEquals(RemoteCommand.SeekTo(12_345), playstateCommand(playstate("Seek", ""","SeekPositionTicks":123450000""")))
        assertEquals(RemoteCommand.SeekBy(-10_000), playstateCommand(playstate("Rewind")))
        assertEquals(RemoteCommand.SeekBy(30_000), playstateCommand(playstate("FastForward")))
    }

    @Test
    fun aStopSaysWhoTookThePlaybackOver() {
        fun stop(by: String) = playstateCommand(playstate("Stop", ""","TakenOverBy":$by"""))
        assertEquals(RemoteCommand.TakenOver(TakenOverBy("TV", "Jellyfin Web")), stop("""{"DeviceName":"TV","Client":"Jellyfin Web","DeviceId":"d1"}"""))
        assertEquals(RemoteCommand.TakenOver(TakenOverBy("TV", null)), stop("""{"DeviceName":"TV","Client":null}"""))
        assertEquals(RemoteCommand.TakenOver(TakenOverBy(null, null)), stop("""{"DeviceName":" ","Client":{}}"""))
        for (by in listOf("null", "\"TV\"", "[]")) assertEquals(RemoteCommand.Stop, stop(by), by) // a stop all the same
        assertEquals(RemoteCommand.Pause, playstateCommand(playstate("Pause", ""","TakenOverBy":{"DeviceName":"TV"}""")))
    }

    @Test
    fun otherMessagesAreNoCommands() {
        for (message in listOf(
            playstate("Explode"), playstate("Seek"), """{"MessageType":"ForceKeepAlive","Data":60}""", """{"MessageType":"KeepAlive"}""",
            """{"MessageType":"Playstate","Data":"Stop"}""", """{"MessageType":"Playstate"}""", "[]", "no json", "",
        )) assertNull(playstateCommand(message), message)
    }

    @Test
    fun theSessionsMessageHasWhatTheSessionListHas() {
        val sessions = sessionsMessage("""{"MessageType":"Sessions","MessageId":"x","Data":[{"Id":"s1","UserId":"u1","DeviceId":"tv","DeviceName":"TV","NowPlayingItem":{"Id":"m1","Type":"Movie"},"PlayState":{"PositionTicks":10,"IsPaused":true}}]}""")
        assertEquals(listOf("s1" to "m1"), sessions?.map { it.id to it.nowPlayingItem?.id })
        assertEquals(emptyList(), sessionsMessage("""{"MessageType":"Sessions","Data":[]}"""))
        // A command on this connection has no player to act on.
        for (message in listOf(playstate("Stop"), """{"MessageType":"Sessions"}""", """{"MessageType":"Sessions","Data":"0,1000"}""", """{"MessageType":"KeepAlive"}""", "[]", "")) {
            assertNull(sessionsMessage(message), message)
        }
    }

    @Test
    fun aLostConnectionIsMadeAgainAfterAGrowingWait() = runTest {
        val tries = mutableListOf<Long>()
        val job = launch { fromSocket<RemoteCommand> { _, _ -> tries += currentTime; throw IOException("no network") }.collect {} }
        advanceTimeBy(80_000)
        assertEquals(listOf(0L, 2_000, 6_000, 14_000, 30_000, 60_000), tries)
        job.cancel()
    }

    @Test
    fun aConnectionThatStoodForAWhileIsMadeAgainSoonAndOneThatWasDroppedAtOnceIsNot() = runTest {
        val tries = mutableListOf<Long>()
        val job = launch {
            fromSocket<RemoteCommand> { onOpen, _ ->
                tries += currentTime
                onOpen()
                if (tries.size == 4) delay(STEADY_MS + 1_000)
                throw CancellationException("the engine closed it") // not a cancellation of the collector
            }.collect {}
        }
        advanceTimeBy(78_000)
        assertEquals(listOf(0L, 2_000, 6_000, 14_000, 77_000), tries)
        job.cancel()
    }

    @Test
    fun listensOnlyWhileItPlaysAndForAWhileAfter() = runTest {
        var connected = false
        var connections = 0
        val commands = flow<RemoteCommand> {
            connected = true
            connections++
            try { awaitCancellation() } finally { connected = false }
        }
        val status = MutableStateFlow(PlayerStatus.Idle)
        val job = launch { listenWhilePlaying(status, commands) {} }
        advanceTimeBy(BETWEEN_STREAMS_MS + 1)
        assertEquals(false, connected)

        status.value = PlayerStatus.Loading
        runCurrent()
        assertEquals(true, connected)
        // From one episode to the next, on the same connection.
        for (s in listOf(PlayerStatus.Playing, PlayerStatus.Ended, PlayerStatus.Idle, PlayerStatus.Loading, PlayerStatus.Playing, PlayerStatus.Paused)) {
            status.value = s
            advanceTimeBy(5_000)
        }
        advanceTimeBy(PAUSED_LISTEN_MS - 10_000)
        assertEquals(true, connected) // the server still shows it as paused: it can be continued elsewhere
        advanceTimeBy(10_000)
        assertEquals(false, connected)
        assertEquals(1, connections)

        status.value = PlayerStatus.Playing
        runCurrent()
        assertEquals(true, connected)
        status.value = PlayerStatus.Ended
        advanceTimeBy(BETWEEN_STREAMS_MS + 1)
        assertEquals(false, connected)
        job.cancel()
    }
}
