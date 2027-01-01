package dev.jellyfinrust.client.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.room.RoomDatabase
import dev.jellyfinrust.client.data.db.AppDatabase
import dev.jellyfinrust.client.download.DownloadBackground
import dev.jellyfinrust.client.download.DownloadTransfer
import dev.jellyfinrust.client.download.FileTransfer
import dev.jellyfinrust.client.download.NoDownloadBackground
import dev.jellyfinrust.client.playback.DeviceCapabilities
import dev.jellyfinrust.client.playback.MediaControls
import dev.jellyfinrust.client.playback.NoMediaControls
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.storage.AppDirs
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What each platform's entry point provides to the shared app. */
interface PlatformServices {
    val dirs: AppDirs
    val deviceName: String
    val httpEngine: HttpClientEngineFactory<*>

    fun databaseBuilder(): RoomDatabase.Builder<AppDatabase>

    /** Makes the window fullscreen for the player; a no-op where there's no such window. */
    val windowController: WindowController get() = NoWindowController

    /** Quits the app (the player's sleep timer); false where the platform has no way to, so the player is left instead. */
    fun exitApp(): Boolean = false

    /**
     * Whether the user has the app in front of them, asked on the main thread. True where [exitApp] does nothing (iOS) and on
     * desktop, where the window stays open: a sleep timer noticed late then only leaves the player.
     */
    val onScreen: Boolean get() = true

    /** Whether the app can be seen: false while it is in the background or the screen is off. Always true on desktop. */
    val appVisible: StateFlow<Boolean> get() = AlwaysVisible

    /** Whether the device's own battery saver (low power mode) is on; false where the system doesn't tell. */
    val systemBatterySaver: StateFlow<Boolean> get() = NoBatterySaver

    /** The length of a minute for the sleep timer's menu; only debug builds change it, to test the timer in seconds. */
    val sleepMinuteMs: Long get() = 60_000L

    /** What this device's player plays as it is, which decides what the server direct plays and what it transcodes. */
    fun deviceCapabilities(): DeviceCapabilities = DeviceCapabilities.Baseline

    /** The system's media controls for what plays (notification, lock screen, headset buttons); none on desktop. */
    val mediaControls: MediaControls get() = NoMediaControls

    /** The levels that swipes on the player's picture change; null where there is no touch screen. */
    val swipeLevels: SwipeLevels? get() = null

    /** What keeps downloads going while the app is not on screen, and notifies about them; nothing on desktop. */
    val downloadBackground: DownloadBackground get() = NoDownloadBackground

    /** What fetches the files of downloads: the app itself, through [http], where it can go on in the background. */
    fun fileTransfer(http: HttpClient): FileTransfer = DownloadTransfer(http)

    /** Keeps the display awake while a video plays or loads; a no-op where the video surface sees to it by itself (iOS). */
    fun setKeepScreenOn(keepOn: Boolean) = Unit

    /** Releases platform resources when the app closes (for example a display wake lock). */
    fun close() = Unit

    /** A player for this platform, or null where playback isn't supported yet. */
    fun createVideoPlayer(): VideoPlayer?

    /**
     * The player's picture. It must add no semantics (no Modifier.background, clickable or
     * semantics): the controls are drawn over it, and accessibility hit tests ignore what's on top.
     */
    @Composable
    fun VideoSurface(player: VideoPlayer, modifier: Modifier)
}

private val AlwaysVisible: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
private val NoBatterySaver: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()
