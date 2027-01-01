package dev.jellyfinrust.client.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.room.Room
import androidx.room.RoomDatabase
import dev.jellyfinrust.client.api.platformEngine
import dev.jellyfinrust.client.data.db.AppDatabase
import dev.jellyfinrust.client.playback.DeviceCapabilities
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.player.mpv.MpvLibraryLoader
import dev.jellyfinrust.client.player.mpv.MpvPlayer
import dev.jellyfinrust.client.player.mpv.MpvUnavailableException
import dev.jellyfinrust.client.player.mpv.MpvVideoSurface
import dev.jellyfinrust.client.storage.AppDirs
import dev.jellyfinrust.client.storage.desktopDataRoot
import io.ktor.client.engine.HttpClientEngineFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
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

    init {
        // JNA unpacks its native helper into the private data folder, not ~/Library/Caches or /tmp.
        if (System.getProperty("jna.tmpdir") == null) System.setProperty("jna.tmpdir", Path(dirs.root, "cache", "jna").toString())
    }

    /** Main.kt binds the window to it with [BindFullscreen]. */
    override val windowController: WindowController = FullscreenState()

    /** Main.kt sets what closes the window and so quits the app; the sleep timer calls it. */
    @Volatile
    var exitHandler: (() -> Unit)? = null

    override fun exitApp(): Boolean {
        val handler = exitHandler ?: return false
        handler()
        return true
    }

    private val background = CoroutineScope(SupervisorJob())

    /** Asked for only once somebody wants to know. */
    override val systemBatterySaver: StateFlow<Boolean> by lazy { batterySaverState(background) }

    private val wakeLockDelegate = lazy { SerialDisplayWakeLock(DisplayWakeLockController(createDisplayWakeLock())) }

    override fun setKeepScreenOn(keepOn: Boolean) {
        if (!keepOn && !wakeLockDelegate.isInitialized()) return
        wakeLockDelegate.value.setActive(keepOn)
    }

    override fun close() {
        background.cancel()
        if (wakeLockDelegate.isInitialized()) wakeLockDelegate.value.close()
    }

    /** The bundled libmpv; throws [MpvUnavailableException] with a message for the user when it can't load. */
    override fun createVideoPlayer(): VideoPlayer = MpvPlayer(MpvLibraryLoader.load())

    /** mpv plays nearly everything. */
    override fun deviceCapabilities(): DeviceCapabilities = DeviceCapabilities.Permissive

    @Composable
    override fun VideoSurface(player: VideoPlayer, modifier: Modifier) {
        if (player is MpvPlayer) MpvVideoSurface(player, modifier)
    }
}
