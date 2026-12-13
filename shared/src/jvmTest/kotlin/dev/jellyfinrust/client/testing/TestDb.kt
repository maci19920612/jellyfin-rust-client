package dev.jellyfinrust.client.testing

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.jellyfinrust.client.data.db.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext

/** An in-memory database; pass a test dispatcher as [context] to run its queries in virtual time. */
fun inMemoryDb(context: CoroutineContext = Dispatchers.IO): AppDatabase = Room.inMemoryDatabaseBuilder<AppDatabase>()
    .setDriver(BundledSQLiteDriver())
    .setQueryCoroutineContext(context)
    .build()
