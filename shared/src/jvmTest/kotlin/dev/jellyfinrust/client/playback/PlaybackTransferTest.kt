package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.PlayStateDto
import dev.jellyfinrust.client.api.SessionInfoDto
import dev.jellyfinrust.client.testing.episode
import dev.jellyfinrust.client.testing.movie
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackTransferTest {
    private fun session(
        id: String = "s1", user: String = "u1", device: String = "tv", item: BaseItemDto? = movie("m1"),
        positionMs: Long = 10_000, paused: Boolean = false, reportedAt: String = "t0", connected: Boolean? = true,
    ) = SessionInfoDto(
        id, user, device, "Living Room TV", item,
        PlayStateDto(positionMs * 10_000, paused, audioStreamIndex = 2, subtitleStreamIndex = -1, mediaSourceId = "ms1"), reportedAt,
        supportsRemoteControl = connected, supportsMediaControl = connected,
    )

    @Test
    fun onlyTheUsersOwnVideosOnOtherDevicesAreElsewhere() {
        val found = playingElsewhere(
            listOf(
                session("own"),
                session("idle", item = null),
                session("this device", device = "phone"),
                session("another user", user = "u2"), // an admin is given everyone's
                session("music", item = BaseItemDto("a1", type = "Audio")),
            ),
            userId = "u1", deviceId = "phone",
        )
        val only = found.single()
        assertEquals("own", only.sessionId)
        assertEquals("Living Room TV", only.deviceName)
        assertEquals(10_000, only.positionMs)
        assertEquals(2, only.audioStreamIndex)
        assertEquals(-1, only.subtitleStreamIndex)
        assertEquals("ms1", only.mediaSourceId)
    }

    @Test
    fun aNegativeAudioTrackIsNotKnown() {
        val s = session().let { it.copy(playState = it.playState!!.copy(audioStreamIndex = -1)) }
        assertNull(playingElsewhere(listOf(s), "u1", "phone").single().audioStreamIndex)
    }

    @Test
    fun theUserIsRecognisedHoweverTheServerWritesTheId() {
        assertEquals(1, playingElsewhere(listOf(session(user = "0a1b2c3d")), userId = "0A1B-2C3D", deviceId = "phone").size)
    }

    @Test
    fun aServerThatDoesNotSayWhatPlaysOffersNothing() {
        // What rust-impl answered before it kept the play state.
        val old = """[{"Id":"s1","UserId":"u1","UserName":"a","Client":"c","LastActivityDate":"2026-01-01T00:00:00+00:00","DeviceName":"TV","DeviceId":"tv","ApplicationVersion":"1","IsActive":true,"SupportsMediaControl":false,"SupportsRemoteControl":false,"ServerId":"srv"}]"""
        assertEquals(emptyList(), playingElsewhere(ApiJson.decodeFromString(old), "u1", "phone"))
    }

    @Test
    fun theServersMessagesAreFilteredAsItsAnswersAreAndALostConnectionIsToldAndMadeAgain() = runTest {
        var connections = 0
        var state = session(positionMs = 20_000)
        val transfer = PlaybackTransfer(
            sessions = { listOf(state) }, command = { _, _ -> throw ApiException.NotFound() }, userId = { "u1" }, deviceId = "phone",
            listen = { onOpen, onSessions ->
                connections++
                onOpen()
                onSessions(listOf(state, session("mine", device = "phone"), session("another user", user = "u2")))
                delay(10_000)
                throw IOException("lost")
            },
            reading = StandardTestDispatcher(testScheduler),
        )
        val seen = mutableListOf<List<String>?>()
        val job = backgroundScope.launch { transfer.changes.collect { now -> seen += now?.map { it.sessionId } } }
        testScheduler.advanceTimeBy(10_001)
        assertEquals(listOf(listOf("s1"), null), seen)

        transfer.takeOver(playingElsewhere(listOf(state), "u1", "phone").single())
        testScheduler.advanceTimeBy(2_000) // connected again: it stands there as it was taken over
        assertEquals(listOf(listOf("s1"), null, emptyList()), seen)
        assertEquals(2, connections)
        job.cancel()
    }

    /** A server with one other device, which [onCommand] makes react. */
    private inner class FakeServer(val scope: TestScope, var state: SessionInfoDto?) {
        val commands = mutableListOf<String>()
        var onCommand: (String) -> Unit = {}
        var refuses = false

        /** The first command gets no answer from the server. */
        var losesFirst = false
        var unreachable = false

        /** What changes at a time to come, so an answer takes a while. */
        private val later = mutableListOf<Pair<Long, () -> Unit>>()
        fun after(ms: Long, change: () -> Unit) { later += scope.currentTime + ms to change }

        val transfer = PlaybackTransfer(
            sessions = { device ->
                if (unreachable) throw ApiException.Network(IOException("x"))
                later.filter { it.first <= scope.currentTime }.also { later -= it.toSet() }.forEach { it.second() }
                listOfNotNull(state).filter { device == null || it.deviceId == device }
            },
            command = { session, command ->
                commands += "$session $command"
                if (refuses) throw ApiException.NotFound()
                onCommand(command)
                if (losesFirst && commands.size == 1) throw ApiException.Network(IOException("timeout"))
            },
            userId = { "u1" },
            deviceId = "phone",
        )
    }

    @Test
    fun goesOnFromWhereTheDeviceIsWhenItIsAskedAndNotFromItsLastReport() = runTest {
        val server = FakeServer(this, session(positionMs = 10_000))
        val offer = server.transfer.elsewhere().single()
        server.onCommand = { command ->
            server.after(300) { server.state = if (command == "Pause") session(positionMs = 18_400, paused = true, reportedAt = "t1") else session(item = null) }
        }
        val from = server.transfer.takeOver(offer)
        assertEquals(18_400, from?.positionMs)
        assertEquals(listOf("s1 Pause", "s1 Stop"), server.commands)
        assertNull(server.state?.nowPlayingItem, "it is over there before playback starts here")
        assertTrue(currentTime < 1_500, "took $currentTime ms")
    }

    @Test
    fun aPausedDeviceIsAskedForItsPositionToo() = runTest {
        val server = FakeServer(this, session(positionMs = 10_000, paused = true))
        val offer = server.transfer.elsewhere().single()
        server.onCommand = { if (it == "Pause") server.state = session(positionMs = 25_000, paused = true, reportedAt = "t1") }
        assertEquals(25_000, server.transfer.takeOver(offer)?.positionMs)
    }

    @Test
    fun aDeviceWithoutAConnectionIsNotWaitedFor() = runTest {
        // The server's web client without a WebSocket, or a device that is gone.
        val server = FakeServer(this, session(positionMs = 10_000, connected = false))
        val offer = server.transfer.elsewhere().single()
        server.state = session(positionMs = 14_000, reportedAt = "t1", connected = false)
        assertEquals(14_000, server.transfer.takeOver(offer)?.positionMs)
        assertEquals(0, currentTime)
        assertEquals(listOf("s1 Stop"), server.commands) // the server keeps it for when the device is back
        assertEquals(emptyList(), server.transfer.elsewhere())
    }

    @Test
    fun aDeviceThatStoppedAndHasNoConnectionIsNotWaitedFor() = runTest {
        val server = FakeServer(this, session())
        val offer = server.transfer.elsewhere().single()
        server.state = session(item = null, connected = false)
        assertNull(server.transfer.takeOver(offer))
        assertEquals(0, currentTime)
    }

    @Test
    fun aServerThatDoesNotSayWhoIsConnectedHasTheDeviceAsked() = runTest {
        val server = FakeServer(this, session(positionMs = 10_000, connected = null))
        server.onCommand = { server.state = if (it == "Pause") session(positionMs = 18_000, paused = true, reportedAt = "t1", connected = null) else session(item = null) }
        assertEquals(18_000, server.transfer.takeOver(server.transfer.elsewhere().single())?.positionMs)
        assertEquals(listOf("s1 Pause", "s1 Stop"), server.commands)
    }

    @Test
    fun aDeviceThatLosesItsConnectionWhileItIsAskedIsNotWaitedForAnyLonger() = runTest {
        val server = FakeServer(this, session(positionMs = 10_000))
        val offer = server.transfer.elsewhere().single()
        server.onCommand = { if (it == "Pause") server.after(500) { server.state = session(positionMs = 10_000, connected = false) } }
        assertEquals(10_000, server.transfer.takeOver(offer)?.positionMs)
        assertEquals(listOf("s1 Pause", "s1 Stop"), server.commands)
        assertTrue(currentTime < 1_000, "waited $currentTime ms")
    }

    @Test
    fun aDeviceThatDoesNotAnswerIsContinuedFromItsLastReport() = runTest {
        val server = FakeServer(this, session(positionMs = 10_000))
        val from = server.transfer.takeOver(server.transfer.elsewhere().single())
        assertEquals(10_000, from?.positionMs)
        assertEquals(listOf("s1 Pause", "s1 Stop"), server.commands) // it may hear of the stop when it is back
        assertTrue(currentTime in 2_000..2_500, "waited $currentTime ms")
    }

    @Test
    fun aDeviceThatIsGoneIsNotOfferedAgainUntilItReports() = runTest {
        val server = FakeServer(this, session())
        server.transfer.takeOver(server.transfer.elsewhere().single())
        assertEquals(emptyList(), server.transfer.elsewhere()) // the server lists it for a while yet
        server.state = session(reportedAt = "t1")
        assertEquals("s1", server.transfer.elsewhere().single().sessionId)
    }

    @Test
    fun aPausedPlayerThatTakesNoCommandsIsNotOfferedAgainUntilItMoves() = runTest {
        // The server's web client: it hears of no command, and reports its pause every ten seconds.
        val server = FakeServer(this, session(positionMs = 20_000, paused = true))
        server.transfer.takeOver(server.transfer.elsewhere().single())
        server.state = session(positionMs = 20_000, paused = true, reportedAt = "t1")
        assertEquals(emptyList(), server.transfer.elsewhere())
        server.state = session(positionMs = 20_000, reportedAt = "t2") // the user plays on there
        assertEquals(1, server.transfer.elsewhere().size)
        server.state = session(positionMs = 90_000, paused = true, reportedAt = "t3")
        assertEquals(1, server.transfer.elsewhere().size)
    }

    @Test
    fun aServerWithoutCommandsIsNotWaitedFor() = runTest {
        val server = FakeServer(this, session(positionMs = 10_000)).apply { refuses = true }
        assertEquals(10_000, server.transfer.takeOver(server.transfer.elsewhere().single())?.positionMs)
        assertEquals(0, currentTime)
    }

    @Test
    fun aPauseWhoseAnswerIsLostStillMovesThePlayback() = runTest {
        val server = FakeServer(this, session(positionMs = 10_000)).apply { losesFirst = true }
        server.onCommand = { server.state = if (it == "Pause") session(positionMs = 18_000, paused = true, reportedAt = "t1") else session(item = null) }
        assertEquals(18_000, server.transfer.takeOver(server.transfer.elsewhere().single())?.positionMs)
        assertEquals(listOf("s1 Pause", "s1 Stop"), server.commands)
    }

    @Test
    fun aDeviceThatStartsItsStreamAfreshWhenItIsAskedIsAskedAgain() = runTest {
        val server = FakeServer(this, session(positionMs = 10_000))
        val offer = server.transfer.elsewhere().single()
        server.onCommand = {
            if (server.commands.size == 1) { // it was just seeking a transcode: it can't pause what isn't there
                server.state = session(item = null)
                server.after(700) { server.state = session(positionMs = 300_000, reportedAt = "t1") }
            } else if (it == "Pause") server.state = session(positionMs = 300_500, paused = true, reportedAt = "t2")
        }
        assertEquals(300_500, server.transfer.takeOver(offer)?.positionMs)
        assertEquals(listOf("s1 Pause", "s1 Pause", "s1 Stop"), server.commands)
    }

    @Test
    fun whatTheDevicePlaysByNowIsContinued() = runTest {
        val server = FakeServer(this, session(item = episode("e1")))
        val offer = server.transfer.elsewhere().single()
        server.state = session(item = episode("e2"), positionMs = 1_000, reportedAt = "t1")
        server.refuses = true
        assertEquals("e2", server.transfer.takeOver(offer)?.item?.id)
    }

    @Test
    fun aDeviceThatStoppedByItselfLeavesTheServersPosition() = runTest {
        val server = FakeServer(this, session())
        val offer = server.transfer.elsewhere().single()
        server.state = session(item = null)
        assertNull(server.transfer.takeOver(offer))
        assertEquals(listOf("s1 Stop"), server.commands) // in case it goes on after all

        server.state = session()
        server.onCommand = { if (it == "Pause") server.state = session(item = null) } // the user closed it at that moment
        assertNull(server.transfer.takeOver(offer))
    }

    @Test
    fun aDeviceBetweenTwoEpisodesIsFollowed() = runTest {
        val server = FakeServer(this, session(item = episode("e1")))
        val offer = server.transfer.elsewhere().single()
        server.state = session(item = null)
        server.after(700) { server.state = session(item = episode("e2"), positionMs = 0, reportedAt = "t1") }
        server.onCommand = { if (it == "Pause") server.state = session(item = episode("e2"), positionMs = 500, paused = true, reportedAt = "t2") }
        val from = server.transfer.takeOver(offer)
        assertEquals("e2" to 500L, from?.let { it.item.id to it.positionMs })
        assertEquals(listOf("s1 Pause", "s1 Stop"), server.commands)
    }

    @Test
    fun whenTheServerCannotBeAskedTheOfferCounts() = runTest {
        val server = FakeServer(this, session(positionMs = 10_000))
        val offer = server.transfer.elsewhere().single()
        server.unreachable = true
        server.refuses = true
        assertEquals(10_000, server.transfer.takeOver(offer)?.positionMs)
    }
}
