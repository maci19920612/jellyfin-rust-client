package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.playback.PlaybackResolver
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
)

/**
 * The player screen's state: creates the platform player off the UI thread, resolves what to
 * play, and hides the controls 3 s after the last mouse movement while playing.
 */
class PlayerModel(
    private val itemId: String,
    private val resolver: PlaybackResolver,
    createPlayer: () -> VideoPlayer?,
    context: CoroutineContext = Dispatchers.Main,
    private val io: CoroutineContext = Dispatchers.IO,
) : ScreenModel(context) {
    private val current = MutableStateFlow(PlayerUi())
    val ui: StateFlow<PlayerUi> = current.asStateFlow()

    private val created = MutableStateFlow<VideoPlayer?>(null)

    /** The player, once created; the surface draws it. */
    val videoPlayer: StateFlow<VideoPlayer?> = created.asStateFlow()

    /** Outside [scope], so the player is released even when the screen closes while it's being created. */
    private val creation: Deferred<VideoPlayer?> = CoroutineScope(io).async { createPlayer() }
    private var hideJob: Job? = null

    init {
        scope.launch { start() }
    }

    private suspend fun start() {
        val resolving = scope.async { resolver.resolve(itemId) }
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
    }

    private fun onPlayerState(state: PlayerState) {
        val previous = current.value.player.status
        current.update {
            it.copy(player = state, error = if (state.status == PlayerStatus.Error) state.error ?: PLAYBACK_FAILED else it.error)
        }
        if (state.status == previous) return
        if (state.status == PlayerStatus.Playing) {
            scheduleHide()
        } else {
            hideJob?.cancel()
            current.update { it.copy(controlsVisible = true) }
        }
    }

    /** The mouse moved or a key was pressed: show the controls, and hide them again 3 s later while playing. */
    fun onUserActivity() {
        current.update { it.copy(controlsVisible = true) }
        scheduleHide()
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

    fun volumeBy(delta: Int) {
        created.value?.setVolume((current.value.player.volume + delta).coerceIn(0, 100))
        onUserActivity()
    }

    /** The user leaves the player: stop the sound at once; [dispose] releases the player. */
    fun close() {
        created.value?.stop()
    }

    override fun dispose() {
        super.dispose()
        CoroutineScope(io).launch {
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
            if (current.value.player.status == PlayerStatus.Playing) current.update { it.copy(controlsVisible = false) }
        }
    }

    private fun fail(message: String) {
        current.update { it.copy(error = message, controlsVisible = true) }
    }

    private fun titleOf(item: BaseItemDto): String =
        if (item.type == "Episode" && item.seriesName != null) "${item.seriesName} · ${episodeLabel(item)}" else item.name

    companion object {
        const val UNSUPPORTED = "Playback isn't supported on this device yet."
        private const val PLAYBACK_FAILED = "Couldn't play this file."
        private const val CONTROLS_TIMEOUT_MS = 3_000L
    }
}
