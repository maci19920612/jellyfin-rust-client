package dev.jellyfinrust.client.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.room.Room
import androidx.room.RoomDatabase
import dev.jellyfinrust.client.api.platformEngine
import dev.jellyfinrust.client.data.db.AppDatabase
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.storage.AppDirs
import io.ktor.client.engine.HttpClientEngineFactory
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.Foundation.NSApplicationSupportDirectory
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
    override val deviceName: String = UIDevice.currentDevice.name
    override val httpEngine: HttpClientEngineFactory<*> = platformEngine

    override fun databaseBuilder(): RoomDatabase.Builder<AppDatabase> {
        dirs.database.parent?.let { SystemFileSystem.createDirectories(it) }
        return Room.databaseBuilder<AppDatabase>(name = dirs.database.toString())
    }

    override fun createVideoPlayer(): VideoPlayer? = null

    @Composable
    override fun VideoSurface(player: VideoPlayer, modifier: Modifier) = Unit
}
