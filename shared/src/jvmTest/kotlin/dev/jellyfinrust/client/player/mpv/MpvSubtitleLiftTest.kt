package dev.jellyfinrust.client.player.mpv

import androidx.compose.ui.unit.IntSize
import dev.jellyfinrust.client.playback.ExternalSubtitle
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.PlayerStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Where libmpv draws raised subtitles, read from the frames of a paused clip. Skipped when libmpv isn't staged. */
class MpvSubtitleLiftTest {
    private var player: MpvPlayer? = null
    private val folder = Files.createTempDirectory("jfr-lift").toFile()

    @AfterTest
    fun release() {
        player?.release()
        folder.deleteRecursively()
    }

    @Test
    fun aTwoLineSubtitleMovesAboveTheControlsAndBack() = runBlocking<Unit> {
        val p = paused("7.srt", "1\n00:00:00,000 --> 00:00:02,000\nFirst line\nSecond line\n")
        val plain = p.pixels()
        p.selectSubtitle(p.state.first { it.subtitleTracks.isNotEmpty() }.subtitleTracks.single().id)
        val resting = p.changedRows(plain) { it.last > HEIGHT * 0.8 }
        p.setSubtitleLift(0.4f)
        val lifted = p.changedRows(plain) { it.last <= HEIGHT * 0.6 }
        // A row more or less: the text may land between two rows, which blurs its edges differently.
        assertTrue(abs((resting.last - resting.first) - (lifted.last - lifted.first)) <= 1, "both lines are there: $lifted, before $resting")
        p.setSubtitleLift(1f) // controls as high as the picture: both lines stay inside it
        val highest = p.changedRows(plain) { it.last < HEIGHT * 0.5 }
        assertTrue(highest.last - highest.first >= resting.last - resting.first - 2, "$highest is cut off, it was $resting")
        p.setSubtitleLift(0f)
        assertEquals(resting, p.changedRows(plain) { it.last > HEIGHT * 0.8 })
    }

    @Test
    fun aPositionedSignStaysWhileTheDialogueMoves() = runBlocking<Unit> {
        val p = paused("7.ass", ASS)
        val plain = p.pixels()
        p.selectSubtitle(p.state.first { it.subtitleTracks.isNotEmpty() }.subtitleTracks.single().id)
        // The sign is on the left, the dialogue in the middle.
        val sign = p.changedRows(plain, 0 until WIDTH / 4) { !it.isEmpty() }
        val resting = p.changedRows(plain, WIDTH / 3 until WIDTH) { it.last > HEIGHT * 0.8 }
        p.setSubtitleLift(0.4f)
        val lifted = p.changedRows(plain, WIDTH / 3 until WIDTH) { it.last <= HEIGHT * 0.6 }
        assertTrue(abs((resting.last - resting.first) - (lifted.last - lifted.first)) <= 1, "$lifted, before $resting")
        assertEquals(sign, p.changedRows(plain, 0 until WIDTH / 4) { !it.isEmpty() })
    }

    private suspend fun paused(name: String, subtitle: String): MpvPlayer {
        val file = File(folder, name).apply { writeText(subtitle) }
        val api = MpvLibraryLoader.load(listOf(MpvTestSupport.libraryDirOrSkip()))
        val p = MpvPlayer(api, mpvOptions() + ("ao" to "null")).also { player = it }
        p.renderer.setTargetSize(IntSize(WIDTH, HEIGHT))
        p.renderer.setVisible(true)
        p.setPaused(true)
        p.open(PlaybackSource.Local(MpvTestSupport.clipPath), listOf(ExternalSubtitle(file.absolutePath, "Test", "eng")), 500)
        withTimeout(10_000) { p.state.first { it.status == PlayerStatus.Paused && it.videoWidth > 0 && it.subtitleTracks.isNotEmpty() } }
        withTimeout(10_000) { p.renderer.frames.first { it > 0 } }
        delay(500) // the frame at the start position
        return p
    }

    /** The colours without their alpha: the image is opaque, but mpv clears that unused byte all around the text, not only where it draws. */
    private fun MpvPlayer.pixels(): IntArray {
        val pixels = IntArray(WIDTH * HEIGHT)
        renderer.draw { image ->
            val bitmap = Bitmap.makeFromImage(image)
            for (y in 0 until HEIGHT) for (x in 0 until WIDTH) pixels[y * WIDTH + x] = bitmap.getColor(x, y) and 0xFFFFFF
            bitmap.close()
        }
        return pixels
    }

    /** The rows, from the first to the last, where the frame differs from [plain] in [columns], once they are as [expected]. */
    private suspend fun MpvPlayer.changedRows(plain: IntArray, columns: IntRange = 0 until WIDTH, expected: (IntRange) -> Boolean): IntRange {
        var rows = IntRange.EMPTY
        repeat(100) {
            val now = pixels()
            val changed = (0 until HEIGHT).filter { y -> columns.any { x -> now[y * WIDTH + x] != plain[y * WIDTH + x] } }
            rows = if (changed.isEmpty()) IntRange.EMPTY else changed.first()..changed.last()
            if (!rows.isEmpty() && expected(rows)) return rows
            delay(50)
        }
        error("the subtitle is at rows $rows of $HEIGHT")
    }

    private companion object {
        const val WIDTH = 640
        const val HEIGHT = 360
        val ASS = """
            [Script Info]
            ScriptType: v4.00+
            PlayResX: 640
            PlayResY: 360
            ScaledBorderAndShadow: yes

            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Default,Arial,24,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,0,2,10,10,10,1

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:00.00,0:00:02.00,Default,,0,0,0,,Dialogue one\NDialogue two
            Dialogue: 1,0:00:00.00,0:00:02.00,Default,,0,0,0,,{\pos(80,330)}SIGN
        """.trimIndent()
    }
}
