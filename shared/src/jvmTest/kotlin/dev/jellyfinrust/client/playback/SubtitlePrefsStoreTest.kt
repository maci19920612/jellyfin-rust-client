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

    @Test
    fun aRefreshFetchesAgainForTheSameOwnerWhileStillOnline() = runTest {
        store.start(backgroundScope, MutableStateFlow(owner), MutableStateFlow(ConnectionState.Online))
        runCurrent()
        assertEquals(1, fetched)
        answer = SubtitlePrefs("eng", "OnlyForced") // changed in the web meanwhile
        store.refresh()
        runCurrent()
        assertEquals(2, fetched)
        assertEquals(SubtitlePrefs("eng", "OnlyForced"), store.stored(owner))
    }

    @Test
    fun aRefreshWhileOfflineFetchesNothing() = runTest {
        store.start(backgroundScope, MutableStateFlow(owner), MutableStateFlow(ConnectionState.Offline))
        runCurrent()
        store.refresh()
        runCurrent()
        assertEquals(0, fetched)
    }

    @Test
    fun switchingUserStoresTheNewCopyUnderTheNewUserAndKeepsTheOld() = runTest {
        val who = MutableStateFlow<Pair<String, String>?>(owner)
        store.start(backgroundScope, who, MutableStateFlow(ConnectionState.Online))
        runCurrent()
        answer = SubtitlePrefs("eng", "OnlyForced")
        who.value = "srv" to "u2"
        runCurrent()
        assertEquals(SubtitlePrefs("hun", "Always"), store.stored(owner))
        assertEquals(SubtitlePrefs("eng", "OnlyForced"), store.stored("srv" to "u2"))
    }

    @Test
    fun aFetchStillInFlightForTheOldUserDoesNotBlockTheNewOnesNorLandInTheirCopy() = runTest {
        val release = kotlinx.coroutines.CompletableDeferred<SubtitlePrefs>()
        var calls = 0
        val slowFirst = SubtitlePrefsStore(dao) { if (calls++ == 0) release.await() else SubtitlePrefs("eng", "Always") }
        val who = MutableStateFlow<Pair<String, String>?>(owner)
        slowFirst.start(backgroundScope, who, MutableStateFlow(ConnectionState.Online))
        runCurrent()
        who.value = "srv" to "u2" // u1's answer is still on its way
        runCurrent()
        assertEquals(SubtitlePrefs("eng", "Always"), slowFirst.stored("srv" to "u2"))
        release.complete(SubtitlePrefs("hun", "None")) // u1's answer arrives late
        runCurrent()
        assertEquals(SubtitlePrefs(), slowFirst.stored(owner))
    }

    @Test
    fun signingOutCancelsAFetchInFlight() = runTest {
        var cancelled = false
        val hanging = SubtitlePrefsStore(dao) {
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        val who = MutableStateFlow<Pair<String, String>?>(owner)
        hanging.start(backgroundScope, who, MutableStateFlow(ConnectionState.Online))
        runCurrent()
        who.value = null
        runCurrent()
        assertEquals(true, cancelled)
    }

    @Test
    fun aFetchAnsweringAfterTheOwnerChangedIsNotStored() = runTest {
        // Even a fetch that can't be cancelled (the answer is already in) must not be filed under the wrong user.
        val who = MutableStateFlow<Pair<String, String>?>(owner)
        val late = SubtitlePrefsStore(dao) {
            who.value = "srv" to "u2" // signed in as someone else while the request ran
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { SubtitlePrefs("hun", "Always") }
        }
        late.start(backgroundScope, who, MutableStateFlow(ConnectionState.Online))
        runCurrent()
        assertEquals(SubtitlePrefs(), late.stored(owner))
    }
}
