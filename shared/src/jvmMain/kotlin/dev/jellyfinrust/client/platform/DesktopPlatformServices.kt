package dev.jellyfinrust.client.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.room.Room
import androidx.room.RoomDatabase
import dev.jellyfinrust.client.api.platformEngine
import dev.jellyfinrust.client.data.db.AppDatabase
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.storage.AppDirs
import dev.jellyfinrust.client.storage.desktopDataRoot
import io.ktor.client.engine.HttpClientEngineFactory
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

class DesktopPlatformServices(
    override val dirs: AppDirs = AppDirs(
        // jfr.dataDir lets development runs use a scratch folder (./gradlew :desktopApp:run -Pjfr.dataDir=...).
        Path(
            System.getProperty("jfr.dataDir")
                ?: desktopDataRoot(System.getProperty("os.name"), System.getenv(), System.getProperty("user.home")),
        ),
    ),
) : PlatformServices {
    override val deviceName: String = System.getenv("COMPUTERNAME")
        ?: System.getenv("HOSTNAME")
        ?: System.getProperty("os.name")

    override val httpEngine: HttpClientEngineFactory<*> = platformEngine

    override fun databaseBuilder(): RoomDatabase.Builder<AppDatabase> {
        dirs.database.parent?.let { SystemFileSystem.createDirectories(it) }
        return Room.databaseBuilder<AppDatabase>(name = dirs.database.toString())
    }

    override fun createVideoPlayer(): VideoPlayer? = null

    @Composable
    override fun VideoSurface(player: VideoPlayer, modifier: Modifier) = Unit
}
