package dev.jellyfinrust.client.testing

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.jellyfinrust.client.data.db.AppDatabase
import kotlinx.coroutines.Dispatchers

fun inMemoryDb(): AppDatabase = Room.inMemoryDatabaseBuilder<AppDatabase>()
    .setDriver(BundledSQLiteDriver())
    .setQueryCoroutineContext(Dispatchers.IO)
    .build()
