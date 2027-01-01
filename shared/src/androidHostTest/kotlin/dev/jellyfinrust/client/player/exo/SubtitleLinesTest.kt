package dev.jellyfinrust.client.player.exo

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.SampleStream
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SubtitleLinesTest {
    private val lines = SubtitleLines()

    private fun line(text: String, from: Int, to: Int) = SubtitleLine(from * 1_000_000L, to * 1_000_000L, text.toByteArray())
    private fun at(second: Int) = lines.at(second * 1_000_000L).map { String(it.data) }

    @Test
    fun theLinesDueAreThoseThatHaveStartedAndNotEnded() {
        listOf(line("long", 1, 9), line("a", 2, 4), line("b", 2, 5), line("next", 4, 6)).forEach(lines::add)
        assertEquals(emptyList<String>(), at(0))
        assertEquals(listOf("long", "a", "b"), at(2))
        assertEquals(listOf("long", "b", "next"), at(4))
        assertEquals(emptyList<String>(), at(9))
    }

    @Test
    fun aLineReadAgainIsThereOnce() {
        repeat(2) { lines.add(line("a", 2, 4)) }
        lines.add(line("b", 2, 4))
        assertEquals(listOf("a", "b"), at(3))
    }

    @Test
    fun linesFarFromWhereTheFileIsReadAreForgottenUnlessStillDue() {
        listOf(line("sign", 0, 7200), line("old", 10, 12), line("new", 3600, 3602)).forEach(lines::add)
        assertEquals(listOf("sign"), at(11))
        assertEquals(listOf("sign", "new"), at(3601))
        lines.add(line("back", 20, 22)) // after a seek back
        assertEquals(listOf("sign"), at(3601))
        assertEquals(listOf("sign", "back"), at(21))
    }

    /** What the queue has left: its format first, then [samples]. */
    private class Queue(val samples: MutableList<SubtitleLine>) : SampleStream {
        private var formatRead = false
        override fun isReady() = samples.isNotEmpty()
        override fun maybeThrowError() = Unit
        override fun skipData(positionUs: Long) = 0
        override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int {
            if (!formatRead) {
                formatRead = true
                formatHolder.format = Format.Builder().build()
                return C.RESULT_FORMAT_READ
            }
            val next = samples.firstOrNull() ?: return C.RESULT_NOTHING_READ
            buffer.timeUs = next.startUs
            if (readFlags and SampleStream.FLAG_OMIT_SAMPLE_DATA == 0) {
                buffer.ensureSpaceForWrite(next.data.size)
                buffer.data!!.put(next.data)
            }
            if (readFlags and SampleStream.FLAG_PEEK == 0) samples.removeAt(0)
            return C.RESULT_BUFFER_READ
        }
    }

    /** Reads as Media3's text renderer does: a look at the next sample, then the sample. */
    private fun CompleteLinesStream.readAll(): List<String> {
        val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        val read = mutableListOf<String>()
        repeat(20) {
            buffer.clear()
            if (readData(FormatHolder(), buffer, SampleStream.FLAG_PEEK or SampleStream.FLAG_OMIT_SAMPLE_DATA) != C.RESULT_BUFFER_READ) return@repeat
            val time = buffer.timeUs
            buffer.clear()
            assertEquals(C.RESULT_BUFFER_READ, readData(FormatHolder(), buffer, 0))
            assertEquals(time, buffer.timeUs)
            buffer.flip()
            read += String(ByteArray(buffer.data!!.remaining()).also { buffer.data!!.get(it) })
        }
        return read
    }

    @Test
    fun aStreamThatStartsInTheMiddleHandsOutWhatTheQueueDroppedAndNothingTwice() {
        val (a, b, c, later) = listOf(line("a", 2, 6), line("b", 2, 6), line("c", 2, 6), line("later", 8, 9)).onEach(lines::add)
        val queue = Queue(mutableListOf(c, later))
        val stream = CompleteLinesStream(queue, lines)
        stream.startAt(3_000_000)
        assertEquals(listOf("a", "b", "c", "later"), stream.readAll())
        // Back again, and the queue has them all: the file was read from there once more.
        queue.samples += listOf(a, b, c, later)
        stream.startAt(3_000_000)
        assertEquals(listOf("a", "b", "c", "later"), stream.readAll())
    }

    @Test
    fun aLineLoadedAfterTheStartComesFromTheQueue() {
        lines.add(line("a", 2, 6))
        val queue = Queue(mutableListOf())
        val stream = CompleteLinesStream(queue, lines)
        stream.startAt(3_000_000)
        queue.samples += listOf(line("a", 2, 6), line("b", 2, 6), line("later", 8, 9)).onEach(lines::add)
        assertEquals(listOf("a", "b", "later"), stream.readAll())
    }

    @Test
    fun fromTheBeginningTheQueueIsPassedOnAsItIs() {
        val all = listOf(line("a", 2, 6), line("b", 2, 6)).onEach(lines::add)
        val stream = CompleteLinesStream(Queue(all.toMutableList()), lines)
        stream.startAt(0)
        assertEquals(listOf("a", "b"), stream.readAll())
    }
}
