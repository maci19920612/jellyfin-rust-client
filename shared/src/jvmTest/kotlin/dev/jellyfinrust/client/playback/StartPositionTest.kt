package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.UserItemDataDto
import dev.jellyfinrust.client.data.db.PlaybackPositionEntity
import kotlin.test.Test
import kotlin.test.assertEquals

class StartPositionTest {
    /** 2026-12-13T12:00:00Z */
    private val noon = 1_797_163_200_000L
    private val hour = 3_600_000L

    private fun local(updatedAt: Long, ticks: Long = 300_000_000, played: Boolean = false) =
        PlaybackPositionEntity("srv1", "u1", "m1", ticks, played, updatedAt, synced = false)

    private fun server(date: String?, ticks: Long = 100_000_000, played: Boolean = false) =
        UserItemDataDto(playbackPositionTicks = ticks, played = played, lastPlayedDate = date)

    @Test
    fun localNewerWins() {
        assertEquals(30_000, chooseStartPositionMs(local(noon), server("2026-12-13T11:00:00.0000000Z")))
    }

    @Test
    fun serverNewerWins() {
        assertEquals(10_000, chooseStartPositionMs(local(noon - hour), server("2026-12-13T12:00:00.869559+00:00")))
        // Offsets count: 13:30+01:00 is 12:30 UTC, after the local noon.
        assertEquals(10_000, chooseStartPositionMs(local(noon), server("2026-12-13T13:30:00+01:00")))
    }

    @Test
    fun noServerDateLocalWins() {
        assertEquals(30_000, chooseStartPositionMs(local(noon), server(null)))
        assertEquals(30_000, chooseStartPositionMs(local(noon), null))
        assertEquals(30_000, chooseStartPositionMs(local(noon), server("not a date")))
    }

    @Test
    fun aPlayedItemWithAPositionResumesFromIt() {
        // Rewatching a played movie and stopping partway: the server keeps Played and the position.
        assertEquals(30_000, chooseStartPositionMs(local(noon, played = true), server("2026-12-13T11:00:00Z")))
        assertEquals(10_000, chooseStartPositionMs(local(noon - hour), server("2026-12-13T12:00:00Z", played = true)))
        // Finishing resets the position (the server does, and so do we), so a finished item starts over.
        assertEquals(0, chooseStartPositionMs(local(noon, ticks = 0, played = true), server("2026-12-13T11:00:00Z")))
    }

    @Test
    fun theDetailsButtonAndThePlayerAgree() {
        val playedWithPosition = server("2026-12-13T12:00:00Z", ticks = 250_000_000, played = true)
        assertEquals(25_000, resumePositionMs(playedWithPosition))
        assertEquals(resumePositionMs(playedWithPosition), chooseStartPositionMs(null, playedWithPosition))
        assertEquals(0, resumePositionMs(null))
    }

    @Test
    fun nothingStartsAtZero() {
        assertEquals(0, chooseStartPositionMs(null, null))
        assertEquals(10_000, chooseStartPositionMs(null, server(null)))
    }

    @Test
    fun anItemCanBeRestartedOnlyWhenItHasAResumePoint() {
        assertEquals(true, canRestart(UserItemDataDto(playbackPositionTicks = 250_000_000)))
        assertEquals(true, canRestart(UserItemDataDto(playbackPositionTicks = 250_000_000, played = true))) // rewatched partway
        assertEquals(false, canRestart(UserItemDataDto(playbackPositionTicks = 0)))
        assertEquals(false, canRestart(UserItemDataDto(playbackPositionTicks = 0, played = true))) // finished: already at 0
        assertEquals(false, canRestart(null))
    }
}
