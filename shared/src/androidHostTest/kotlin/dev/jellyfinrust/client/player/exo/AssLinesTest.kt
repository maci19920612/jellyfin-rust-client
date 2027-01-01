package dev.jellyfinrust.client.player.exo

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import dev.jellyfinrust.client.platform.AppVisibility
import dev.jellyfinrust.client.playback.PlaybackSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * Plays a real file through the whole Android player: silence with the lines of ass-lines.ass embedded, and an SRT track.
 * Made with `ffmpeg -f lavfi -i anullsrc=r=8000:cl=mono -i ass-lines.ass -i <two lines>.srt -t 12 -map 0 -map 1 -map 2
 * -c:a pcm_u8 -c:s:0 ass -c:s:1 srt ass-lines.mkv`. From 2 s: First, Second, Sign (to 5 s) and Top; from 4 s to 7 s: Later.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssLinesTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val file = File.createTempFile("ass-lines", ".mkv", app.cacheDir)
    private val player = ExoVideoPlayer(app, AppVisibility(app))

    @Before
    fun open() {
        file.writeBytes(AssLinesTest::class.java.getResourceAsStream("/ass-lines.mkv")!!.readBytes())
        shadowOf(Looper.getMainLooper()).idle()
        // Robolectric's sound plays as fast as it is written. Without it the player goes by the clock, which the test moves.
        player.exo!!.run { trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build() }
        player.open(PlaybackSource.Local(file.path), emptyList(), 0)
        player.setPaused(true)
        waitUntil("the tracks are known") { player.state.value.subtitleTracks.size == 2 }
        player.selectSubtitle(SRT) // something has to play
    }

    @After
    fun release() {
        player.release()
        shadowOf(Looper.getMainLooper()).idle()
        file.delete()
    }

    /** Lets time go by, for the player's own thread as well, until [condition] holds. */
    private fun waitUntil(what: String, condition: () -> Boolean) {
        repeat(1000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            if (condition()) return
            Thread.sleep(2)
        }
        throw AssertionError("$what: never; shown are ${shown()} at ${player.exo?.currentPosition} ms, ${player.state.value}")
    }

    private fun shown(): Set<String> = player.exo!!.currentCues.cues.map { it.text.toString() }.also { assertEquals("each once: $it", it.size, it.toSet().size) }.toSet()

    private fun waitForLines(vararg lines: String) = waitUntil("${lines.toList()} shown") { shown() == lines.toSet() }

    private fun playTo(ms: Long) {
        player.setPaused(false)
        waitUntil("$ms ms reached") { player.exo!!.currentPosition >= ms }
        player.setPaused(true)
    }

    private companion object {
        const val ASS = 0
        const val SRT = 1
    }

    private val atTwo = arrayOf("First", "Second", "Sign", "Top")

    @Test
    fun linesThatStartTogetherAreShownTogetherAsTheFilePlays() {
        player.selectSubtitle(ASS)
        playTo(2_200)
        waitForLines(*atTwo)
        playTo(4_200)
        waitForLines(*atTwo, "Later")
        playTo(5_200)
        waitForLines("First", "Second", "Top", "Later")
        playTo(7_200)
        waitForLines()
    }

    @Test
    fun aTrackSwitchedOnInTheMiddleShowsAllLinesDue() {
        playTo(4_500)
        player.selectSubtitle(ASS)
        waitForLines(*atTwo, "Later")
        // Each still ends at its own time.
        playTo(5_200)
        waitForLines("First", "Second", "Top", "Later")
        playTo(6_200)
        waitForLines("Later")
    }

    @Test
    fun aSeekIntoTheMiddleShowsAllLinesDue() {
        player.selectSubtitle(ASS)
        playTo(500)
        player.seekTo(4_500)
        waitForLines(*atTwo, "Later")
        player.seekTo(8_500)
        waitForLines("Alone")
        player.seekTo(2_500) // what was read is gone, so the file is read again
        waitForLines(*atTwo)
    }

    @Test
    fun onlyAssTracksCarryTheirLines() {
        val formats = player.exo!!.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.map { it.getTrackFormat(0) }
        assertEquals(listOf("text/x-ssa", "application/x-subrip"), formats.map { it.codecs })
        assertTrue(formats[0].customData is SubtitleLines)
        assertNull(formats[1].customData)
        playTo(2_500)
        waitForLines("Plain")
    }

    @Test
    fun theLinesAreDrawnAtTheirOwnPlacesAndDialogueAboveTheControls() {
        val view = PlayerView(app).apply { followCaptionStyle(subtitleView!!) }
        player.attach(view)
        player.selectSubtitle(ASS)
        player.seekTo(4_500)
        waitForLines(*atTwo, "Later")
        fun rows() = drawnRows(view)
        val places = mapOf("top" to 15..40, "sign" to 60..90, "later" to 150..180)
        fun Set<Int>.assertOthersDrawn() = places.forEach { (name, rows) -> assertTrue("$name in $this", rows.any { it in this }) }
        rows().apply {
            assertOthersDrawn()
            assertEquals("two lines of dialogue in $this", 2, blocks(this, 260))
            assertTrue(max() > 325)
        }
        player.setSubtitleLift(0.3f)
        shadowOf(Looper.getMainLooper()).idle()
        rows().apply {
            assertOthersDrawn()
            assertEquals("two lines of dialogue in $this", 2, blocks(this, 185))
            assertTrue("above the controls: $this", max() <= 0.7 * 360)
        }
        player.detach(view)
    }

    /** The rows of a picture of 640 by 360, as large as the file says its text is laid out for, that have something drawn in them. */
    private fun drawnRows(view: PlayerView): Set<Int> {
        val subtitles = view.subtitleView!!
        subtitles.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY))
        subtitles.layout(0, 0, 640, 360)
        val picture = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        subtitles.draw(Canvas(picture))
        return (0 until 360).filter { y -> (0 until 640).any { x -> Color.alpha(picture.getPixel(x, y)) > 128 } }.toSet()
    }

    /** How many separate runs of rows there are from [from] down. */
    private fun blocks(rows: Set<Int>, from: Int) = rows.count { it >= from && it - 1 !in rows }
}
