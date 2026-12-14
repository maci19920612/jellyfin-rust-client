package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class StreamingBitrateTest {
    private var clock = 0L
    private val asked = mutableListOf<Int>()

    /** A link of [mbps]: downloading n bytes takes n * 8 / rate seconds of the fake clock. */
    private fun link(mbps: Long): suspend (Int) -> Long = { size ->
        asked += size
        clock += size * 8L * 1000 / (mbps * 1_000_000)
        size.toLong()
    }

    private fun meter(download: suspend (Int) -> Long) = StreamingBitrate(download, now = { clock })

    @Test
    fun aSlowLinkIsMeasuredWithOneSmallDownloadAndScaledDown() = runTest {
        val bitrate = meter(link(10)).limit("u")
        assertEquals(listOf(500_000), asked) // 500 kB takes 400 ms at 10 Mbit/s: long enough to trust
        assertEquals(7_000_000L, bitrate) // 70%, as the web
    }

    @Test
    fun aFastLinkIsMeasuredAgainWithABiggerDownload() = runTest {
        val bitrate = meter(link(400)).limit("u")
        assertEquals(listOf(500_000, 2_000_000, 4_000_000), asked) // still short, so asked again, up to 4 MB
        assertEquals(StreamingBitrate.MAX_BITRATE, bitrate) // 280 Mbit/s is over the cap
    }

    @Test
    fun theLimitNeverRisesAboveTheWebsMaximum() = runTest {
        assertEquals(120_000_000L, meter(link(100_000)).limit("u"))
    }

    @Test
    fun aVerySlowLinkStillGetsAFloor() = runTest {
        assertEquals(StreamingBitrate.MIN_BITRATE, meter { size -> clock += 100_000; size.toLong() }.limit("u")) // 80 kbit/s
    }

    @Test
    fun theMeasurementIsKeptAndNotRepeatedBeforeEveryPlay() = runTest {
        val m = meter(link(10))
        m.limit("u")
        clock += 10 * 60_000
        m.limit("u")
        assertEquals(1, asked.size)
        clock += 25 * 60_000 // past the lifetime
        m.limit("u")
        assertEquals(2, asked.size)
    }

    @Test
    fun eachUserHasTheirOwnMeasurement() = runTest {
        val m = meter(link(10))
        m.limit("a")
        m.limit("b")
        assertEquals(2, asked.size)
    }

    @Test
    fun aFailedTestGivesTheDefaultAndIsNotRetriedForAWhile() = runTest {
        var calls = 0
        val m = meter { calls++; throw ApiException.NotFound() }
        assertEquals(StreamingBitrate.DEFAULT_BITRATE, m.limit("u"))
        assertEquals(StreamingBitrate.DEFAULT_BITRATE, m.limit("u"))
        assertEquals(1, calls)
        clock += 2 * 60_000
        m.limit("u")
        assertEquals(2, calls)
    }

    @Test
    fun aDownloadThatRanOutOfTimeCountsWhatArrivedOverTheTimeItTookAndIsKept() = runTest {
        var calls = 0
        // 100 kB in the 8 s the test was given: 100 kbit/s, which is what the link does.
        val m = meter { calls++; clock += 8_000; 100_000 }
        assertEquals(StreamingBitrate.MIN_BITRATE, m.limit("u")) // 70 kbit/s is under the floor, and it is not the default
        m.limit("u")
        assertEquals(1, calls) // not repeated for every play
    }

    @Test
    fun aShortReadStopsTheRampAtOnce() = runTest {
        meter { size -> asked += size; clock += 100; (size / 4).toLong() }.limit("u")
        assertEquals(listOf(500_000), asked)
    }

    @Test
    fun aShortReadCountsOnlyWhatArrived() = runTest {
        val bitrate = meter { size -> clock += 1_000; (size / 2).toLong() }.limit("u")
        assertEquals(1_400_000L, bitrate) // 250 kB of the 500 kB in 1 s is 2 Mbit/s, 70% of it
    }
}
