package dev.jellyfinrust.client.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.room.RoomDatabase
import dev.jellyfinrust.client.data.db.AppDatabase
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.storage.AppDirs
import io.ktor.client.engine.HttpClientEngineFactory

/** What each platform's entry point provides to the shared app. */
interface PlatformServices {
    val dirs: AppDirs
    val deviceName: String
    val httpEngine: HttpClientEngineFactory<*>

    fun databaseBuilder(): RoomDatabase.Builder<AppDatabase>

    /** Makes the window fullscreen for the player; a no-op where there's no such window. */
    val windowController: WindowController get() = NoWindowController

    /** A player for this platform, or null where playback isn't supported yet. */
    fun createVideoPlayer(): VideoPlayer?

    /**
     * The player's picture. It must add no semantics (no Modifier.background, clickable or
     * semantics): the controls are drawn over it, and accessibility hit tests ignore what's on top.
     */
    @Composable
    fun VideoSurface(player: VideoPlayer, modifier: Modifier)
}
