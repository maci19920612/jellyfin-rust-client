package dev.jellyfinrust.client.testing

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.room.Room
import androidx.room.RoomDatabase
import dev.jellyfinrust.client.api.platformEngine
import dev.jellyfinrust.client.data.db.AppDatabase
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.platform.PlatformServices
import dev.jellyfinrust.client.storage.AppDirs
import io.ktor.client.engine.HttpClientEngineFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory

/** Platform services for tests: an in-memory database and a temp data folder. */
class FakePlatformServices(
    override val dirs: AppDirs = AppDirs(Path(SystemTemporaryDirectory, "jfr-test-${System.nanoTime()}")),
    private val player: VideoPlayer? = null,
    private val database: () -> RoomDatabase.Builder<AppDatabase> = { Room.inMemoryDatabaseBuilder<AppDatabase>() },
    override val sleepMinuteMs: Long = 60_000L,
    private val onExit: () -> Boolean = { true },
    override val onScreen: Boolean = true,
    override val appVisible: StateFlow<Boolean> = MutableStateFlow(true),
    override val systemBatterySaver: StateFlow<Boolean> = MutableStateFlow(false),
    private val capabilities: dev.jellyfinrust.client.playback.DeviceCapabilities = dev.jellyfinrust.client.playback.DeviceCapabilities.Baseline,
    override val mediaControls: dev.jellyfinrust.client.playback.MediaControls = dev.jellyfinrust.client.playback.NoMediaControls,
    override val swipeLevels: dev.jellyfinrust.client.platform.SwipeLevels? = null,
    override val downloadBackground: dev.jellyfinrust.client.download.DownloadBackground = dev.jellyfinrust.client.download.NoDownloadBackground,
) : PlatformServices {
    /** The threads that asked for the capabilities (a real device lists every codec: not on the UI thread). */
    val capabilityThreads = java.util.concurrent.CopyOnWriteArrayList<String>()
    override fun deviceCapabilities(): dev.jellyfinrust.client.playback.DeviceCapabilities {
        capabilityThreads += Thread.currentThread().name
        return capabilities
    }
    override fun exitApp(): Boolean = onExit()
    override val deviceName = "Test"
    override val httpEngine: HttpClientEngineFactory<*> = platformEngine
    override fun databaseBuilder(): RoomDatabase.Builder<AppDatabase> = database()
    override fun createVideoPlayer(): VideoPlayer? = player

    @Composable
    override fun VideoSurface(player: VideoPlayer, modifier: Modifier) = Unit
}
