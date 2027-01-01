package dev.jellyfinrust.client.settings

import dev.jellyfinrust.client.data.db.KeyValueDao
import dev.jellyfinrust.client.data.db.KeyValueEntity
import dev.jellyfinrust.client.testing.FakeKeyValueDao
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsStoreTest {
    private val dao = FakeKeyValueDao()

    @Test
    fun theNextEpisodePlaysUntilSomethingElseIsChosen() = runTest {
        val store = SettingsStore(dao, this)
        store.load()
        assertEquals(AfterEpisode.PlayNext, store.afterEpisode.value.value)
    }

    @Test
    fun aChoiceHoldsAtOnceAndIsThereAfterARestart() = runTest {
        for (choice in AfterEpisode.entries) {
            val store = SettingsStore(dao, this)
            store.afterEpisode.set(choice)
            assertEquals(choice, store.afterEpisode.value.value)
            runCurrent()
            val restarted = SettingsStore(dao, this)
            restarted.load()
            assertEquals(choice, restarted.afterEpisode.value.value)
        }
    }

    @Test
    fun aSavedTextThatMeansNothingIsTheDefault() = runTest {
        SettingsStore(dao, this).afterEpisode.set(AfterEpisode.Exit)
        runCurrent()
        dao.values.keys.toList().forEach { dao.values[it] = "PlayTheOneAfterThat" }
        val store = SettingsStore(dao, this)
        store.load()
        assertEquals(AfterEpisode.PlayNext, store.afterEpisode.value.value)
    }

    @Test
    fun overscrollEffectsAreOffUntilTheyAreTurnedOnAndThatIsRemembered() = runTest {
        assertEquals(false, SettingsStore(dao, this).apply { load() }.overscrollEffects.value.value)
        for (on in listOf(true, false)) {
            SettingsStore(dao, this).overscrollEffects.set(on)
            runCurrent()
            assertEquals(on, SettingsStore(dao, this).apply { load() }.overscrollEffects.value.value)
        }
        SettingsStore(dao, this).overscrollEffects.set(true)
        runCurrent()
        dao.values.keys.toList().forEach { dao.values[it] = "only on Sundays" }
        assertEquals(false, SettingsStore(dao, this).apply { load() }.overscrollEffects.value.value)
    }

    @Test
    fun theLastOfQuickChangesIsTheOneSaved() = runTest {
        val firstSave = CompletableDeferred<Unit>()
        var saves = 0
        val slow = object : KeyValueDao by dao {
            override suspend fun put(entry: KeyValueEntity) {
                if (saves++ == 0) firstSave.await()
                dao.put(entry)
            }
        }
        val store = SettingsStore(slow, this)
        store.afterEpisode.set(AfterEpisode.Ask)
        runCurrent()
        store.afterEpisode.set(AfterEpisode.Exit)
        runCurrent()
        firstSave.complete(Unit)
        runCurrent()
        assertEquals(listOf("Exit"), dao.values.values.toList())
    }

    @Test
    fun aChoiceThatCantBeSavedStillHolds() = runTest {
        val broken = object : KeyValueDao by dao {
            override suspend fun put(entry: KeyValueEntity) = error("the disk is full")
        }
        val store = SettingsStore(broken, this)
        store.afterEpisode.set(AfterEpisode.Ask)
        runCurrent()
        assertEquals(AfterEpisode.Ask, store.afterEpisode.value.value)
    }

    @Test
    fun batterySaverModeDefaultsToFollowSystemAndPersistsChoices() = runTest {
        val initial = SettingsStore(dao, this)
        initial.load()
        assertEquals(BatterySaverMode.FollowSystem, initial.batterySaverMode.value.value)

        for (mode in BatterySaverMode.entries) {
            val store = SettingsStore(dao, this)
            store.batterySaverMode.set(mode)
            assertEquals(mode, store.batterySaverMode.value.value)
            runCurrent()
            val restarted = SettingsStore(dao, this)
            restarted.load()
            assertEquals(mode, restarted.batterySaverMode.value.value)
        }

        dao.values["setting:batterySaverMode"] = "UltraTurbo"
        val fallback = SettingsStore(dao, this)
        fallback.load()
        assertEquals(BatterySaverMode.FollowSystem, fallback.batterySaverMode.value.value)
    }

    @Test
    fun effectiveBatterySaverCombinesSettingWithSystemState() {
        assertEquals(false, isBatterySaverActive(BatterySaverMode.FollowSystem, systemActive = false))
        assertEquals(true, isBatterySaverActive(BatterySaverMode.FollowSystem, systemActive = true))
        assertEquals(true, isBatterySaverActive(BatterySaverMode.On, systemActive = false))
        assertEquals(true, isBatterySaverActive(BatterySaverMode.On, systemActive = true))
        assertEquals(false, isBatterySaverActive(BatterySaverMode.Off, systemActive = false))
        assertEquals(false, isBatterySaverActive(BatterySaverMode.Off, systemActive = true))
    }
}
