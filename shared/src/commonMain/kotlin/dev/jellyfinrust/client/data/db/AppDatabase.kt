package dev.jellyfinrust.client.data.db

import androidx.room.AutoMigration
import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor

@Database(
    entities = [
        SessionEntity::class,
        KeyValueEntity::class,
        DownloadEntity::class,
        OfflineContainerEntity::class,
        PlaybackPositionEntity::class,
        CachedResponseEntity::class,
    ],
    version = 2,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
    exportSchema = true,
)
@ConstructedBy(AppDatabaseConstructor::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun keyValueDao(): KeyValueDao
    abstract fun downloadDao(): DownloadDao
    abstract fun offlineContainerDao(): OfflineContainerDao
    abstract fun playbackPositionDao(): PlaybackPositionDao
    abstract fun cachedResponseDao(): CachedResponseDao
}

@Suppress("KotlinNoActualForExpect") // Room's KSP processor generates the actuals.
expect object AppDatabaseConstructor : RoomDatabaseConstructor<AppDatabase> {
    override fun initialize(): AppDatabase
}
