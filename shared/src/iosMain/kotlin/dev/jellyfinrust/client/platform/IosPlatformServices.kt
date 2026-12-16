package dev.jellyfinrust.client.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.room.Room
import androidx.room.RoomDatabase
import dev.jellyfinrust.client.api.platformEngine
import dev.jellyfinrust.client.data.db.AppDatabase
import dev.jellyfinrust.client.playback.DeviceCapabilities
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.player.mpv.IosMpvPlayer
import dev.jellyfinrust.client.player.mpv.IosVideoSurface
import dev.jellyfinrust.client.player.mpv.mpvOptions
import dev.jellyfinrust.client.storage.AppDirs
import io.ktor.client.engine.HttpClientEngineFactory
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSNumber
import platform.Foundation.NSProcessInfo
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

    init {
        excludeFromBackup(dirs.root)
    }

    override val deviceName: String = UIDevice.currentDevice.name
    override val httpEngine: HttpClientEngineFactory<*> = platformEngine

    override fun databaseBuilder(): RoomDatabase.Builder<AppDatabase> {
        dirs.database.parent?.let { SystemFileSystem.createDirectories(it) }
        return Room.databaseBuilder<AppDatabase>(name = dirs.database.toString())
    }

    /** ContentView.swift hides the status bar and the home indicator while it says so ([observeFullscreen]). */
    override val windowController: WindowController = IosFullscreen

    /** Decoded by the chip and drawn from where it lies; the simulator has no such decoder. */
    override fun createVideoPlayer(): VideoPlayer = IosMpvPlayer(mpvOptions(hwdec = if (isSimulator) "no" else "videotoolbox"))

    override fun deviceCapabilities(): DeviceCapabilities = DeviceCapabilities.Permissive

    @Composable
    override fun VideoSurface(player: VideoPlayer, modifier: Modifier) {
        if (player is IosMpvPlayer) IosVideoSurface(player, modifier)
    }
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
