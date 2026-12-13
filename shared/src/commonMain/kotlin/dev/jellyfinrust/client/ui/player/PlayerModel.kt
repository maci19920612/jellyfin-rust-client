package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.platform.NoWindowController
import dev.jellyfinrust.client.platform.WindowController
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.ui.details.episodeLabel
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

data class PlayerUi(
    val title: String = "",
    val player: PlayerState = PlayerState(),
    val controlsVisible: Boolean = true,
    val error: String? = null,
    val fullscreen: Boolean = false,
)

/**
 * The player screen's state: creates the platform player off the UI thread, resolves what to
 * play, hides the controls 3 s after the last mouse movement while playing, and reports playback
 * (start, progress every 10 s while playing, and the end when playback ends or the player closes).
 */
class PlayerModel(
    private val itemId: String,
    private val resolver: PlaybackResolver,
    createPlayer: () -> VideoPlayer?,
    private val reporter: PlaybackReporting,
    private val window: WindowController = NoWindowController,
    context: CoroutineContext = Dispatchers.Main,
    private val io: CoroutineContext = Dispatchers.IO,
    /** Where the player is released after the screen closes; the app passes work it waits for at exit. */
    private val cleanup: CoroutineScope = CoroutineScope(io),
    /** Runs before the item is fetched: waits for an earlier playback's stop report, so it resumes where that one ended. */
    private val beforeResolve: suspend () -> Unit = {},
) : ScreenModel(context) {
    private val current = MutableStateFlow(PlayerUi())
    val ui: StateFlow<PlayerUi> = current.asStateFlow()

    private val created = MutableStateFlow<VideoPlayer?>(null)

    /** The player, once created; the surface draws it. */
    val videoPlayer: StateFlow<VideoPlayer?> = created.asStateFlow()

    /** Outside [scope], so the player is released even when the screen closes while it's being created. */
    private val creation: Deferred<VideoPlayer?> = CoroutineScope(io).async { createPlayer() }
    private var hideJob: Job? = null

    /** An audio or subtitle menu is open: its popup gets the mouse, so the controls must stay. */
    private var menuOpen = false

    /** What is playing, once resolved; reporting begins again if the user replays it after the end. */
    private var playing: ResolvedPlayback? = null
    private var reporting = false

    /** The player made the window fullscreen, so leaving the player leaves fullscreen; a choice made elsewhere stays. */
    private var madeFullscreen = false

    /** The last position the player reported while the file was loaded; null until it has loaded. */
    private var lastLoadedPositionMs: Long? = null

    init {
        scope.launch { start() }
        scope.launch {
            window.isFullscreen.collect { fs ->
                if (!fs) madeFullscreen = false
                current.update { it.copy(fullscreen = fs) }
            }
        }
    }

    private suspend fun start() {
        val resolving = scope.async {
            beforeResolve()
            resolver.resolve(itemId)
        }
        val player = try {
            creation.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            resolving.cancel()
            return fail(e.message ?: "The video player couldn't start.")
        }
        if (player == null) {
            resolving.cancel()
            return fail(UNSUPPORTED)
        }
        created.value = player
        scope.launch { player.state.collect(::onPlayerState) }
        val resolved = try {
            resolving.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return fail(e.message ?: "Couldn't load this item.")
        }
        current.update { it.copy(title = titleOf(resolved.item)) }
        player.open(resolved.source, resolved.subtitles, resolved.startPositionMs)
        playing = resolved
        beginReport(resolved.startPositionMs)
        scope.launch {
            while (true) {
                delay(PROGRESS_INTERVAL_MS)
                val state = current.value.player
                if (reporting && state.status == PlayerStatus.Playing) reporter.progress(state.positionMs, state.durationMs, paused = false)
            }
        }
    }

    private fun beginReport(startPositionMs: Long) {
        val resolved = playing ?: return
        reporter.begin(resolved.item, resolved.mediaSourceId, storeLocally = resolved.source is PlaybackSource.Local, startPositionMs)
        reporting = true
    }

    private fun endReport(state: PlayerState, ended: Boolean) {
        if (!reporting) return
        reporting = false
        reporter.end(reportablePosition(state), state.durationMs, ended)
    }

    /**
     * Only a loaded file's position is where the user is. Otherwise (still loading, or failed) report
     * the last loaded position, or the resume point if it never loaded, so closing early or a
     * failure never moves the server's position back.
     */
    private fun reportablePosition(state: PlayerState): Long =
        if (state.status.isLoaded()) state.positionMs else lastLoadedPositionMs ?: playing?.startPositionMs ?: state.positionMs

    private fun PlayerStatus.isLoaded() =
        this == PlayerStatus.Playing || this == PlayerStatus.Paused || this == PlayerStatus.Buffering || this == PlayerStatus.Ended

    /** The player's own state is newer than [ui]'s copy, which is updated a moment later. */
    private fun latestPlayerState(): PlayerState = created.value?.state?.value ?: current.value.player

    private fun onPlayerState(state: PlayerState) {
        if (state.status.isLoaded()) lastLoadedPositionMs = state.positionMs
        val previous = current.value.player.status
        current.update {
            it.copy(player = state, error = if (state.status == PlayerStatus.Error) state.error ?: PLAYBACK_FAILED else it.error)
        }
        if (state.status == previous) return
        when (state.status) {
            PlayerStatus.Ended -> endReport(state, ended = true)
            PlayerStatus.Paused -> if (reporting) reporter.progress(state.positionMs, state.durationMs, paused = true)
            PlayerStatus.Playing -> if (!reporting) beginReport(state.positionMs) // played again after the end
            else -> Unit
        }
        if (state.status == PlayerStatus.Playing) {
            scheduleHide()
        } else {
            hideJob?.cancel()
            current.update { it.copy(controlsVisible = true) }
        }
    }

    /** A key or button; [PlayerAction.Close] is the screen's to handle (it leaves the player). */
    fun onAction(action: PlayerAction) {
        when (action) {
            PlayerAction.TogglePause -> togglePause()
            is PlayerAction.SeekBy -> seekBy(action.ms)
            is PlayerAction.VolumeBy -> volumeBy(action.delta)
            PlayerAction.ToggleMute -> {
                created.value?.setMuted(!current.value.player.muted)
                onUserActivity()
            }
            PlayerAction.ToggleFullscreen -> setFullscreen(!window.isFullscreen.value)
            PlayerAction.ExitFullscreen -> setFullscreen(false)
            PlayerAction.Close -> close()
        }
    }

    /** The mouse moved or a key was pressed: show the controls, and hide them again 3 s later while playing. */
    fun onUserActivity() {
        current.update { it.copy(controlsVisible = true) }
        scheduleHide()
    }

    fun setMenuOpen(open: Boolean) {
        menuOpen = open
        if (open) {
            hideJob?.cancel()
            current.update { it.copy(controlsVisible = true) }
        } else {
            onUserActivity()
        }
    }

    private fun setFullscreen(fullscreen: Boolean) {
        madeFullscreen = fullscreen
        window.setFullscreen(fullscreen)
    }

    private fun leaveFullscreenIfMine() {
        if (madeFullscreen && window.isFullscreen.value) setFullscreen(false)
    }

    fun togglePause() {
        val player = created.value ?: return
        when (current.value.player.status) {
            PlayerStatus.Playing, PlayerStatus.Buffering -> player.setPaused(true)
            PlayerStatus.Paused -> player.setPaused(false)
            PlayerStatus.Ended -> {
                player.seekTo(0)
                player.setPaused(false)
            }
            else -> Unit
        }
    }

    fun seekBy(ms: Long) {
        created.value?.seekBy(ms)
        onUserActivity()
    }

    fun seekTo(ms: Long) {
        created.value?.seekTo(ms)
        onUserActivity()
    }

    fun volumeBy(delta: Int) = setVolume(current.value.player.volume + delta)

    fun setVolume(percent: Int) {
        created.value?.setVolume(percent.coerceIn(0, 100))
        onUserActivity()
    }

    fun selectAudio(id: Int) {
        created.value?.selectAudio(id)
    }

    fun selectSubtitle(id: Int?) {
        created.value?.selectSubtitle(id)
    }

    /** The user leaves the player: report the end, stop the sound at once, and leave the fullscreen it entered. */
    fun close() {
        endReport(latestPlayerState(), ended = false)
        created.value?.stop()
        leaveFullscreenIfMine()
    }

    override fun dispose() {
        endReport(latestPlayerState(), ended = false)
        leaveFullscreenIfMine()
        super.dispose()
        cleanup.launch(io) {
            val player = try {
                creation.await()
            } catch (_: Throwable) {
                null
            }
            player?.release()
        }
    }

    private fun scheduleHide() {
        hideJob?.cancel()
        hideJob = scope.launch {
            delay(CONTROLS_TIMEOUT_MS)
            if (!menuOpen && current.value.player.status == PlayerStatus.Playing) current.update { it.copy(controlsVisible = false) }
        }
    }

    private fun fail(message: String) {
        current.update { it.copy(error = message, controlsVisible = true) }
    }

    private fun titleOf(item: BaseItemDto): String =
        if (item.type == "Episode" && item.seriesName != null) {
            listOf(item.seriesName, episodeNumbers(item), item.name).filter { it.isNotEmpty() }.joinToString(" - ")
        } else {
            item.name
        }

    private fun episodeNumbers(item: BaseItemDto): String =
        listOfNotNull(item.parentIndexNumber?.let { "S$it" }, item.indexNumber?.let { "E$it" }).joinToString(":")

    companion object {
        const val UNSUPPORTED = "Playback isn't supported on this device yet."
        private const val PLAYBACK_FAILED = "Couldn't play this file."
        private const val CONTROLS_TIMEOUT_MS = 3_000L
        private const val PROGRESS_INTERVAL_MS = 10_000L
    }
}
