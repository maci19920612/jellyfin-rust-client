package dev.jellyfinrust.client.player.exo

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.StreamKey
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ForwardingMediaSourceFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.CueDecoder

/*
 * Media3 shows all lines of an ASS track that are due together, but only while the track plays on. Each line is a sample of
 * its own in the track's queue, and Media3 takes every one for a point to start from: where playback gets into a line (the
 * track is switched on, or a seek stays inside the buffer) it starts from the last sample at or before the position and
 * drops those before, which may still be due. A track that is off loses them as playback passes. (1.12.0-rc02 is the same.)
 *
 * So the lines are also kept beside the queue ([SubtitleLines], filled as the file is read, carried by the track's format),
 * and a stream that starts in the middle hands out first what is due there ([CompleteLinesStream]).
 */

/** Media3's own source factory, whose embedded ASS tracks show every line that is due. */
@UnstableApi
internal fun completeLinesSourceFactory(context: Context): MediaSource.Factory {
    val extractors = object : ForwardingExtractorsFactory(DefaultExtractorsFactory()) {
        override fun createExtractors() = super.createExtractors().keepingLines()
        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>) =
            super.createExtractors(uri, responseHeaders).keepingLines()
    }
    return object : ForwardingMediaSourceFactory(DefaultMediaSourceFactory(context, extractors)) {
        override fun createMediaSource(mediaItem: MediaItem): MediaSource = CompleteLinesSource(super.createMediaSource(mediaItem))
    }
}

/** A line of an ASS track as Media3 queues it: its cues, encoded, and the time it is shown, in the file's time. */
internal class SubtitleLine(val startUs: Long, val endUs: Long, val data: ByteArray) {
    fun sameAs(startUs: Long, data: ByteArray) = this.startUs == startUs && this.data.contentEquals(data)
}

/** The lines of one track around the place the file was last read at. Filled by the loading thread, read by the playback thread. */
internal class SubtitleLines {
    private val lines = ArrayList<SubtitleLine>()

    /** Adds [line], unless it is there already (the file was read again after a seek), and forgets those far from it. */
    @Synchronized
    fun add(line: SubtitleLine) {
        lines.removeAll { it.endUs < line.startUs - KEPT_US || it.startUs > line.startUs + KEPT_US || it.sameAs(line.startUs, line.data) }
        lines += line
    }

    /** The lines shown at [timeUs], in the order they start. */
    @Synchronized
    fun at(timeUs: Long): List<SubtitleLine> = lines.filter { timeUs >= it.startUs && timeUs < it.endUs }.sortedBy { it.startUs }

    // Formats, and so tracks, are compared with what they carry: this is no difference between two of them.
    override fun equals(other: Any?) = other is SubtitleLines
    override fun hashCode() = 0

    private companion object {
        /** More than the player buffers ahead, which is how far the reading can be from what is shown. */
        const val KEPT_US = 120_000_000L
    }
}

/** ASS comes embedded in Matroska only. */
@UnstableApi
private fun Array<Extractor>.keepingLines(): Array<Extractor> =
    Array(size) { i -> this[i].let { if (it.underlyingImplementation is MatroskaExtractor) LineKeepingExtractor(it) else it } }

@UnstableApi
private class LineKeepingExtractor(extractor: Extractor) : ForwardingExtractor(extractor) {
    override fun init(output: ExtractorOutput) = super.init(
        object : ForwardingExtractorOutput(output) {
            private val texts = HashMap<Int, TrackOutput>()
            override fun track(id: Int, type: Int): TrackOutput =
                if (type == C.TRACK_TYPE_TEXT) texts.getOrPut(id) { LineKeepingOutput(super.track(id, type)) } else super.track(id, type)
        },
    )
}

/** Passes everything on, and keeps the lines if the track turns out to be ASS. */
@UnstableApi
internal class LineKeepingOutput(output: TrackOutput) : ForwardingTrackOutput(output) {
    private val lines = SubtitleLines()
    private val decoder = CueDecoder()
    private var ass = false
    private var sample = ByteArray(0)

    override fun format(format: Format) {
        ass = format.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES && format.codecs == MimeTypes.TEXT_SSA
        super.format(if (ass) format.buildUpon().setCustomData(lines).build() else format)
    }

    // Parsed subtitles arrive this way, a whole sample at a time.
    override fun sampleData(data: ParsableByteArray, length: Int) {
        if (ass) sample = data.data.copyOfRange(data.position, data.position + length)
        super.sampleData(data, length)
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        // Before the queue has it, so that no stream finds a line in the queue alone.
        if (ass && sample.size == size) lines.add(SubtitleLine(timeUs, decoder.decode(timeUs, sample, 0, size).endTimeUs, sample))
        super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
    }
}

@UnstableApi
private class CompleteLinesSource(source: MediaSource) : WrappingMediaSource(source) {
    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        CompleteLinesPeriod(super.createPeriod(id, allocator, startPositionUs))

    override fun releasePeriod(mediaPeriod: MediaPeriod) = super.releasePeriod((mediaPeriod as CompleteLinesPeriod).period)
}

/** [period], with a [CompleteLinesStream] for each track that carries [SubtitleLines]. */
@UnstableApi
private class CompleteLinesPeriod(val period: MediaPeriod) : MediaPeriod by period, MediaPeriod.Callback {
    private var callback: MediaPeriod.Callback? = null
    private var selected: List<CompleteLinesStream> = emptyList()

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        period.prepare(this, positionUs)
    }

    override fun onPrepared(mediaPeriod: MediaPeriod) { callback?.onPrepared(this) }

    override fun onContinueLoadingRequested(source: MediaPeriod) { callback?.onContinueLoadingRequested(this) }

    override fun selectTracks(
        selections: Array<out ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long,
    ): Long {
        val inner = Array(streams.size) { i -> streams[i].let { if (it is CompleteLinesStream) it.stream else it } }
        val startUs = period.selectTracks(selections, mayRetainStreamFlags, inner, streamResetFlags, positionUs)
        for (i in streams.indices) {
            val stream = inner[i]
            val kept = streams[i] as? CompleteLinesStream
            val lines = selections[i]?.selectedFormat?.customData as? SubtitleLines
            streams[i] = when {
                stream == null || lines == null -> stream
                kept?.stream === stream -> kept
                else -> CompleteLinesStream(stream, lines)
            }
            if (streamResetFlags[i]) (streams[i] as? CompleteLinesStream)?.startAt(startUs)
        }
        selected = streams.filterIsInstance<CompleteLinesStream>()
        return startUs
    }

    override fun seekToUs(positionUs: Long): Long {
        val startUs = period.seekToUs(positionUs)
        selected.forEach { it.startAt(startUs) }
        return startUs
    }

    // Kotlin's delegation leaves out the methods a Java interface has a body for.
    override fun getStreamKeys(trackSelections: List<ExoTrackSelection>): List<StreamKey> = period.getStreamKeys(trackSelections)
    override fun setUsesStreamPrerollFlags() = period.setUsesStreamPrerollFlags()
    override fun setEndPositionUs(endPositionUs: Long): Long = period.setEndPositionUs(endPositionUs)
}

/** [stream], preceded by the lines due where it starts. Those are left out when the stream has them as well. Playback thread only. */
@UnstableApi
internal class CompleteLinesStream(val stream: SampleStream, private val lines: SubtitleLines) : SampleStream by stream {
    private var startUs = 0L

    /** Lines handed out, or about to be, ahead of the stream. */
    private var ahead: List<SubtitleLine> = emptyList()
    private val next = ArrayDeque<SubtitleLine>()
    private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

    fun startAt(positionUs: Long) {
        startUs = positionUs
        ahead = lines.at(positionUs)
        next.clear()
        next += ahead
    }

    override fun isReady() = next.isNotEmpty() || stream.isReady

    override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int {
        if (readFlags and SampleStream.FLAG_REQUIRE_FORMAT != 0) return stream.readData(formatHolder, buffer, readFlags)
        if (next.isEmpty() && ahead.isNotEmpty() && skipRepeats(formatHolder)) return C.RESULT_FORMAT_READ
        val line = next.firstOrNull() ?: return stream.readData(formatHolder, buffer, readFlags)
        buffer.setFlags(C.BUFFER_FLAG_KEY_FRAME)
        buffer.timeUs = line.startUs
        if (readFlags and SampleStream.FLAG_OMIT_SAMPLE_DATA == 0) {
            buffer.ensureSpaceForWrite(line.data.size)
            buffer.data!!.put(line.data)
        }
        if (readFlags and SampleStream.FLAG_PEEK == 0) next.removeFirst()
        return C.RESULT_BUFFER_READ
    }

    /**
     * Goes past the samples that were handed out [ahead] already. One from before the start that wasn't (it is over, or it was
     * loaded since) becomes the [next]. True if the stream gave its format instead, which it does once.
     */
    private fun skipRepeats(formatHolder: FormatHolder): Boolean {
        while (next.isEmpty()) {
            buffer.clear()
            when (stream.readData(formatHolder, buffer, SampleStream.FLAG_PEEK or SampleStream.FLAG_OMIT_SAMPLE_DATA)) {
                C.RESULT_FORMAT_READ -> return true
                C.RESULT_NOTHING_READ -> return false
            }
            if (buffer.isEndOfStream || buffer.timeUs > startUs) return false
            buffer.clear()
            if (stream.readData(formatHolder, buffer, 0) != C.RESULT_BUFFER_READ) return false
            buffer.flip()
            val data = ByteArray(buffer.data!!.remaining()).also { buffer.data!!.get(it) }
            if (ahead.none { it.sameAs(buffer.timeUs, data) }) next += SubtitleLine(buffer.timeUs, C.TIME_UNSET, data)
        }
        return false
    }
}
