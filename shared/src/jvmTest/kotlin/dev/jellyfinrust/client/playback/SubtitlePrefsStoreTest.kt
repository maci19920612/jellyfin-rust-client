package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.testing.FakeKeyValueDao
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class SubtitlePrefsStoreTest {
    private val dao = FakeKeyValueDao()
    private val owner = "srv" to "u1"
    private var fetched = 0
    private var answer = SubtitlePrefs("hun", "Always")
    private val store = SubtitlePrefsStore(dao) { fetched++; answer }

    @Test
    fun nothingStoredMeansTheDefaults() = runTest {
        assertEquals(SubtitlePrefs(), store.stored(owner))
        assertEquals(SubtitlePrefs(), store.stored(null))
    }

    @Test
    fun theFetchedCopyIsStoredPerServerAndUser() = runTest {
        store.start(backgroundScope, MutableStateFlow(owner), MutableStateFlow(ConnectionState.Online))
        runCurrent()
        assertEquals(SubtitlePrefs("hun", "Always"), store.stored(owner))
        assertEquals(SubtitlePrefs(), store.stored("srv" to "u2"))
        assertEquals(SubtitlePrefs(), store.stored("other" to "u1"))
    }

    @Test
    fun nothingIsFetchedWhileOfflineButTheStoredCopyIsStillRead() = runTest {
        store.start(backgroundScope, MutableStateFlow(owner), MutableStateFlow(ConnectionState.Online))
        runCurrent()
        val offline = MutableStateFlow(ConnectionState.Offline)
        val other = SubtitlePrefsStore(dao) { fetched++; error("must not be called") }
        other.start(backgroundScope, MutableStateFlow(owner), offline)
        runCurrent()
        assertEquals(1, fetched)
        assertEquals(SubtitlePrefs("hun", "Always"), other.stored(owner))
    }

    @Test
    fun itIsFetchedAgainWhenTheServerComesBackOrSomeoneSignsIn() = runTest {
        val connection = MutableStateFlow(ConnectionState.Offline)
        val who = MutableStateFlow<Pair<String, String>?>(null)
        store.start(backgroundScope, who, connection)
        runCurrent()
        assertEquals(0, fetched) // offline and signed out
        connection.value = ConnectionState.Online
        runCurrent()
        assertEquals(0, fetched) // nobody signed in
        who.value = owner
        runCurrent()
        assertEquals(1, fetched)
        connection.value = ConnectionState.Offline
        runCurrent()
        answer = SubtitlePrefs("eng", "OnlyForced")
        connection.value = ConnectionState.Online
        runCurrent()
        assertEquals(2, fetched)
        assertEquals(SubtitlePrefs("eng", "OnlyForced"), store.stored(owner))
    }

    @Test
    fun aFailedFetchKeepsTheCopyAlreadyStored() = runTest {
        store.start(backgroundScope, MutableStateFlow(owner), MutableStateFlow(ConnectionState.Online))
        runCurrent()
        val failing = SubtitlePrefsStore(dao) { throw java.io.IOException("server unwell") }
        val connection = MutableStateFlow(ConnectionState.Online)
        failing.start(backgroundScope, MutableStateFlow(owner), connection)
        runCurrent()
        assertEquals(SubtitlePrefs("hun", "Always"), failing.stored(owner))
    }

    @Test
    fun aFetchThatNeverFinishesLeavesTheStoredCopyInUse() = runTest {
        store.start(backgroundScope, MutableStateFlow(owner), MutableStateFlow(ConnectionState.Online))
        runCurrent()
        val hanging = SubtitlePrefsStore(dao) { kotlinx.coroutines.awaitCancellation() }
        hanging.start(backgroundScope, MutableStateFlow(owner), MutableStateFlow(ConnectionState.Online))
        runCurrent()
        assertEquals(SubtitlePrefs("hun", "Always"), hanging.stored(owner))
    }
}
