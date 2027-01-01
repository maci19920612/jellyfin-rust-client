package dev.jellyfinrust.client.platform

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import java.io.File
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.room.Room
import androidx.room.RoomDatabase
import dev.jellyfinrust.client.api.platformEngine
import dev.jellyfinrust.client.data.db.AppDatabase
import dev.jellyfinrust.client.download.AndroidDownloadBackground
import dev.jellyfinrust.client.download.DownloadBackground
import dev.jellyfinrust.client.playback.DeviceCapabilities
import dev.jellyfinrust.client.playback.MediaControls
import dev.jellyfinrust.client.player.session.AndroidMediaControls
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.player.exo.ExoVideoPlayer
import dev.jellyfinrust.client.player.exo.followCaptionStyle
import dev.jellyfinrust.client.storage.AppDirs
import io.ktor.client.engine.HttpClientEngineFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

class AndroidPlatformServices(
    private val context: Context,
    /** Tells the player when the app is on screen; made by the application before its first activity. */
    private val visibility: AppVisibility,
) : PlatformServices {
    override val dirs = AppDirs(Path(context.filesDir.absolutePath))
    override val deviceName: String = Build.MODEL
    override val httpEngine: HttpClientEngineFactory<*> = platformEngine

    override fun databaseBuilder(): RoomDatabase.Builder<AppDatabase> {
        dirs.database.parent?.let { SystemFileSystem.createDirectories(it) }
        return Room.databaseBuilder<AppDatabase>(context.applicationContext, dirs.database.toString())
    }

    /** MainActivity hides the system bars and turns to landscape while it says so ([BindSystemBars], [BindOrientation]). */
    override val windowController: WindowController = FullscreenState()

    /** The running activity, set by MainActivity while it exists: the sleep timer finishes it. */
    @Volatile
    var activity: Activity? = null

    /**
     * Removes the task, so the app is gone from the recents too. Keep-screen-on needs no clearing: it
     * is a flag of the player's view, which is gone once the player screen is.
     */
    override fun exitApp(): Boolean {
        val a = activity ?: return false
        a.runOnUiThread {
            a.finishAndRemoveTask()
        }
        return true
    }

    override val onScreen: Boolean get() = visibility.visible
    override val appVisible: StateFlow<Boolean> = visibility.state

    override val systemBatterySaver: StateFlow<Boolean> = batterySaver(context.applicationContext)

    /**
     * In a debuggable build, a file `debug-sleep-minute-ms` in the app's private files sets the length of a
     * sleep-timer "minute" in ms, to test the timer in seconds. Release builds always use 60 s.
     */
    override val sleepMinuteMs: Long
        get() {
            val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            if (!debuggable) return 60_000L
            return runCatching { File(context.filesDir, "debug-sleep-minute-ms").readText().trim().toLong() }.getOrNull()?.takeIf { it > 0 }?.coerceAtMost(3_600_000L) ?: 60_000L
        }

    override fun createVideoPlayer(): VideoPlayer = ExoVideoPlayer(context, visibility)

    /** The media notification and lock-screen controls, with the service that keeps playback going in the background. */
    override val mediaControls: MediaControls = AndroidMediaControls(context)

    /** The brightness of the player's window and the device's media volume. */
    override val swipeLevels = SwipeLevels(AndroidScreenBrightness(context) { activity?.window }, AndroidMediaVolume(context))

    /** The job or service that keeps downloads going in the background, and their notification. */
    override val downloadBackground: DownloadBackground = AndroidDownloadBackground(context, visibility) { activity }

    private val capabilities by lazy { androidDeviceCapabilities() }
    override fun deviceCapabilities(): DeviceCapabilities = capabilities

    /** Whether the player's picture keeps the screen on: the player screen says so while a video plays or loads. */
    private val pictureKeepsScreenOn = MutableStateFlow(false)

    override fun setKeepScreenOn(keepOn: Boolean) {
        pictureKeepsScreenOn.value = keepOn
    }

    /** The picture and subtitles; the app draws its own controls on top. */
    @OptIn(UnstableApi::class)
    @Composable
    override fun VideoSurface(player: VideoPlayer, modifier: Modifier) {
        val exo = player as? ExoVideoPlayer ?: return
        val screenOn by pictureKeepsScreenOn.collectAsState()
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    subtitleView?.let(::followCaptionStyle)
                }
            },
            // The ExoPlayer is built on the main thread just after the player object: attach it once it exists.
            update = { view ->
                view.keepScreenOn = screenOn
                if (view.player == null) view.post { exo.attach(view) }
            },
            onRelease = { view -> exo.detach(view) },
            modifier = modifier,
        )
    }
}

/** The device's battery saver, followed for as long as the app lives. */
private fun batterySaver(context: Context): StateFlow<Boolean> {
    val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    val state = MutableStateFlow(false)
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            state.value = power.isPowerSaveMode
        }
    }
    // Only the system can send it, so the receiver needs no protection from other apps.
    context.registerReceiver(receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
    state.value = power.isPowerSaveMode // after it began to listen, so that no change is missed
    return state
}
