package dev.jellyfinrust.client.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.decode.BlackholeDecoder
import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import dev.jellyfinrust.client.api.TrickplayInfoDto
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.Trickplay
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Sheets are loaded into the disk cache ahead while playing, and a hover then asks for the same URL. */
@OptIn(ExperimentalTestApi::class)
class PlayerTrickplayPreloadUiTest {
    // 600 s, a frame per 10 s, 4 x 4 frames a sheet: 160 s a sheet, four sheets.
    private val info = TrickplayInfoDto(320, 180, 4, 4, 60, 10_000, 1)
    private val trickplay = Trickplay("http://h", "m1", "m1", listOf(info))
    private val requests: MutableList<ImageRequest> = Collections.synchronizedList(mutableListOf())

    private fun playing(positionMs: Long, controls: Boolean = true) = PlayerUi(
        title = "T", controlsVisible = controls, trickplay = trickplay,
        player = PlayerState(status = PlayerStatus.Playing, positionMs = positionMs, durationMs = 600_000, volume = 80),
    )

    private fun recordingLoader() {
        val recorder = object : Interceptor {
            override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                requests += chain.request
                return ErrorResult(null, chain.request, RuntimeException("recorded"))
            }
        }
        SingletonImageLoader.setUnsafe(ImageLoader.Builder(PlatformContext.INSTANCE).components { add(recorder) }.build())
    }

    @AfterTest
    fun restoreLoader() = SingletonImageLoader.reset()

    private fun preloads() = requests.filter { it.decoderFactory is BlackholeDecoder.Factory }.map { it.data.toString() }
    private fun url(sheet: Int) = trickplay.sheetUrl(info, sheet)

    @Test
    fun theSheetsAreLoadedAheadOncePerPlayingSheetEvenWithTheControlsHidden() = runComposeUiTest {
        recordingLoader()
        var ui by mutableStateOf(playing(0, controls = false))
        setContent { JellyfinTheme { PlayerContent(ui, surface = {}, onAction = {}, onSeek = {}) } }
        waitUntil(timeoutMillis = 2_000) { preloads().size >= 2 }
        // Several ticks inside the same sheet ask for nothing more.
        for (ms in listOf(5_000L, 20_000L, 100_000L)) {
            ui = playing(ms, controls = false)
            waitForIdle()
        }
        Thread.sleep(300)
        waitForIdle()
        assertEquals(listOf(url(0), url(1)), preloads().sorted())
        val first = requests.first { it.decoderFactory is BlackholeDecoder.Factory }
        assertEquals(CachePolicy.DISABLED, first.memoryCachePolicy)
        // Into sheet 1: one new batch, sheets 1 and 2.
        ui = playing(170_000, controls = false)
        waitUntil(timeoutMillis = 2_000) { preloads().size >= 4 }
        Thread.sleep(300)
        assertEquals(listOf(url(0), url(1), url(1), url(2)), preloads().sorted())
    }

    @Test
    fun aHoverAsksForTheSameUrlTheSheetWasLoadedAheadAs() = runComposeUiTest {
        recordingLoader()
        setContent { JellyfinTheme { Box(Modifier.width(800.dp)) { PlayerContent(playing(170_000), surface = {}, onAction = {}, onSeek = {}) } } }
        onNodeWithTag("player.seek").performMouseInput { moveTo(center) } // 300 s: frame 30, sheet 1
        waitUntil(timeoutMillis = 2_000) { requests.any { it.decoderFactory !is BlackholeDecoder.Factory } }
        val shown = requests.first { it.decoderFactory !is BlackholeDecoder.Factory }
        assertEquals(url(1), shown.data.toString())
        assertTrue(url(1) in preloads())
        assertEquals(CachePolicy.ENABLED, shown.memoryCachePolicy)
    }

    @Test
    fun withTheBatterySaverASheetIsLoadedOnlyForThePreviewThatNeedsIt() = runComposeUiTest {
        recordingLoader()
        var batterySaver by mutableStateOf(true)
        setContent {
            JellyfinTheme {
                Box(Modifier.width(800.dp)) { PlayerContent(playing(0), surface = {}, onAction = {}, onSeek = {}, batterySaver = batterySaver) }
            }
        }
        Thread.sleep(300)
        waitForIdle()
        assertTrue(requests.isEmpty(), "$requests")

        onNodeWithTag("player.seek").performMouseInput { moveTo(center) }
        waitUntil(timeoutMillis = 2_000) { requests.isNotEmpty() }
        assertEquals(setOf(url(1)), requests.map { it.data.toString() }.toSet())
        assertTrue(preloads().isEmpty())

        batterySaver = false
        waitUntil(timeoutMillis = 2_000) { preloads().size >= 2 }
    }
}
