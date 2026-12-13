package dev.jellyfinrust.client.ui.details

import dev.jellyfinrust.client.testing.episode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FormattingTest {
    @Test
    fun runtime() {
        assertEquals("1h 52m", formatRuntime(67_200_000_000))
        assertEquals("45m", formatRuntime(27_000_000_000))
        assertEquals("1m", formatRuntime(600_000_000))
        assertEquals("1m", formatRuntime(600_200_000)) // 60.02 s, as the server reports a 60 s clip
        assertEquals("1m", formatRuntime(200_000_000)) // under a minute still shows 1m
        assertEquals("2m", formatRuntime(1_000_000_000)) // 100 s rounds to the nearest minute
        assertNull(formatRuntime(null))
        assertNull(formatRuntime(0))
    }

    @Test
    fun position() {
        assertEquals("12:31", formatPosition(751_000))
        assertEquals("1:02:03", formatPosition(3_723_000))
        assertEquals("0:00", formatPosition(0))
        assertEquals("0:00", formatPosition(-5))
    }

    @Test
    fun episodeLabels() {
        assertEquals("S1:E2 · Pilot", episodeLabel(episode("e1", season = 1, number = 2, name = "Pilot")))
        assertEquals("Pilot", episodeLabel(episode("e1", name = "Pilot").copy(parentIndexNumber = null, indexNumber = null)))
    }

    @Test
    fun bytesInDecimalUnits() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("999 B", formatBytes(999))
        assertEquals("1.0 KB", formatBytes(1_000))
        assertEquals("19.7 MB", formatBytes(19_675_354))
        assertEquals("2.0 MB", formatBytes(1_981_887))
        assertEquals("4.3 GB", formatBytes(4_294_967_296))
    }

    @Test
    fun bytesThatRoundUpTo1000MoveToTheNextUnit() {
        assertEquals("1.0 MB", formatBytes(999_999)) // 999.999 KB rounds to 1000.0 KB
        assertEquals("1.0 GB", formatBytes(999_960_000)) // 999.96 MB
        assertEquals("999.9 KB", formatBytes(999_940)) // stays when it rounds below 1000
        assertEquals("1000.0 TB", formatBytes(999_999_999_999_999)) // no unit past TB
    }
}
