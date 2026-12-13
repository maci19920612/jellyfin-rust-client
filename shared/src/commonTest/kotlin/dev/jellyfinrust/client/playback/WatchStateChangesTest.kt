package dev.jellyfinrust.client.playback

import kotlin.test.Test
import kotlin.test.assertEquals

class WatchStateChangesTest {
    @Test
    fun eachScreenSeesWhatChangedSinceItsOwnMark() {
        val changes = WatchStateChanges()
        val library = changes.mark()
        changes.record(listOf("m1"))
        val home = changes.mark()
        changes.record(listOf("e1", "s1"))
        assertEquals(setOf("m1", "e1", "s1"), changes.changedSince(library))
        assertEquals(setOf("e1", "s1"), changes.changedSince(home))
        assertEquals(emptySet(), changes.changedSince(changes.mark()))
    }

    @Test
    fun anItemPlayedAgainCountsAsChangedAgain() {
        val changes = WatchStateChanges()
        changes.record(listOf("m1"))
        val mark = changes.mark()
        changes.record(listOf("m1"))
        assertEquals(setOf("m1"), changes.changedSince(mark))
    }
}
