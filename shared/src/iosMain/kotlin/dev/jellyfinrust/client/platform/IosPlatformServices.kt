package dev.jellyfinrust.client.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.room.Room
import androidx.room.RoomDatabase
import dev.jellyfinrust.client.api.platformEngine
import dev.jellyfinrust.client.data.db.AppDatabase
import dev.jellyfinrust.client.download.DownloadBackground
import dev.jellyfinrust.client.download.FileTransfer
import dev.jellyfinrust.client.download.IosDownloadBackground
import dev.jellyfinrust.client.download.SystemFileTransfer
import dev.jellyfinrust.client.download.UrlSessionDownloads
import dev.jellyfinrust.client.playback.DeviceCapabilities
import dev.jellyfinrust.client.playback.MediaControls
import dev.jellyfinrust.client.player.mpv.IosMediaControls
import dev.jellyfinrust.client.player.mpv.UiBackgroundTime
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.player.mpv.IosMpvPlayer
import dev.jellyfinrust.client.player.mpv.IosVideoSurface
import dev.jellyfinrust.client.player.mpv.iosMpvOptions
import dev.jellyfinrust.client.storage.AppDirs
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineFactory
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSProcessInfoPowerStateDidChangeNotification
import platform.Foundation.lowPowerModeEnabled
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.UIKit.UIDevice

class IosPlatformServices : PlatformServices {
    override val dirs = AppDirs(
        Path(
            NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String,
            "JellyfinRust",
        ),
    )

    private val visible = MutableStateFlow(true)
    override val appVisible: StateFlow<Boolean> = visible.asStateFlow()

    override val systemBatterySaver: StateFlow<Boolean> = lowPowerMode()

    init {
        excludeFromBackup(dirs.root)
        visible.value = IosAppState.observe { visible.value = it }.inForeground // from the start and for as long as the app lives
    }

    override val deviceName: String = UIDevice.currentDevice.name
    override val httpEngine: HttpClientEngineFactory<*> = platformEngine

    override fun databaseBuilder(): RoomDatabase.Builder<AppDatabase> {
        dirs.database.parent?.let { SystemFileSystem.createDirectories(it) }
        return Room.databaseBuilder<AppDatabase>(name = dirs.database.toString())
    }

    /** ContentView.swift hides the status bar and the home indicator and turns to landscape while it says so ([observeFullscreen]). */
    override val windowController: WindowController = IosFullscreen

    /** The player sets up the GPU, which iOS forbids in the background: an app left meanwhile makes it on return. */
    override fun createVideoPlayer(): VideoPlayer {
        IosAppState.awaitForeground()
        return IosMpvPlayer(iosMpvOptions(isSimulator), UiBackgroundTime())
    }

    /** The lock screen's and Control Centre's Now Playing, and the buttons of a headset. */
    override val mediaControls: MediaControls = IosMediaControls()

    /** iOS has no way for an app to set the phone's volume: there the swipe changes the player's own. */
    override val swipeLevels = SwipeLevels(iosScreenBrightness(), deviceVolume = null)

    /** The system fetches the files of downloads, so that they go on while the app is suspended. */
    private val downloads: SystemFileTransfer = SystemFileTransfer(
        UrlSessionDownloads(UrlSessionDownloads.backgroundConfiguration()) { background.eventsTold() },
        dirs.downloadsRoot,
        mayReorder = { IosAppState.inForeground },
    )

    override fun fileTransfer(http: HttpClient): FileTransfer = downloads

    private val background = IosDownloadBackground(downloads.waiting, UiBackgroundTime("Between two downloads"))

    override val downloadBackground: DownloadBackground = background

    override fun deviceCapabilities(): DeviceCapabilities = DeviceCapabilities.Permissive

    @Composable
    override fun VideoSurface(player: VideoPlayer, modifier: Modifier) {
        if (player is IosMpvPlayer) IosVideoSurface(player, modifier)
    }
}

/** The phone's low power mode, followed for as long as the app lives. */
private fun lowPowerMode(): StateFlow<Boolean> {
    val process = NSProcessInfo.processInfo
    val state = MutableStateFlow(false)
    NSNotificationCenter.defaultCenter.addObserverForName(NSProcessInfoPowerStateDidChangeNotification, `object` = null, queue = null) {
        state.value = process.lowPowerModeEnabled
    }
    state.value = process.lowPowerModeEnabled // after it began to listen, so that no change is missed
    return state
}

private val isSimulator = NSProcessInfo.processInfo.environment["SIMULATOR_UDID"] != null

/**
 * Keeps the data folder (database with the session token, downloads) out of iCloud and computer
 * backups, as Android does with allowBackup=false.
 */
@OptIn(ExperimentalForeignApi::class)
private fun excludeFromBackup(folder: Path) {
    SystemFileSystem.createDirectories(folder)
    NSURL.fileURLWithPath(folder.toString(), isDirectory = true)
        .setResourceValue(NSNumber(bool = true), forKey = NSURLIsExcludedFromBackupKey, error = null)
}
