package dev.jellyfinrust.client.settings

import dev.jellyfinrust.client.data.db.KeyValueDao
import dev.jellyfinrust.client.data.db.KeyValueEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the player does when an episode has ended and another one follows. */
enum class AfterEpisode { PlayNext, Ask, Exit }

/** When the app saves battery: as the device does, always or never. */
enum class BatterySaverMode { FollowSystem, On, Off }

/** Whether the app saves battery, given the user's [mode] and whether the device does ([systemActive]). */
fun isBatterySaverActive(mode: BatterySaverMode, systemActive: Boolean): Boolean = when (mode) {
    BatterySaverMode.FollowSystem -> systemActive
    BatterySaverMode.On -> true
    BatterySaverMode.Off -> false
}

/**
 * The app's own settings, kept on this device for whoever is signed in. A new one is a property
 * here, made with [setting]: that is all it takes to be observed and remembered.
 */
class SettingsStore(
    private val dao: KeyValueDao,
    /** Where a change is saved: work the app finishes before it exits. */
    private val scope: CoroutineScope,
) {
    private val all = mutableListOf<Setting<*>>()

    val afterEpisode: Setting<AfterEpisode> =
        setting("afterEpisode", AfterEpisode.PlayNext, read = { name -> AfterEpisode.entries.firstOrNull { it.name == name } }, write = { it.name })

    /** What it comes to, with the device's own mode, is `AppGraph.batterySaverActive`. */
    val batterySaverMode: Setting<BatterySaverMode> =
        setting("batterySaverMode", BatterySaverMode.FollowSystem, read = { name -> BatterySaverMode.entries.firstOrNull { it.name == name } }, write = { it.name })

    /** Whether lists and scrolling screens stretch, glow or bounce at their end, as the platform does it. */
    val overscrollEffects: Setting<Boolean> = setting("overscrollEffects", false, read = String::toBooleanStrictOrNull, write = Boolean::toString)

    /** Reads what was saved. Until then every setting has its default, so it is called before anything is shown. */
    suspend fun load() = all.forEach { it.load() }

    /** [read] answers null for a text it doesn't know (a later version's choice): the default is used then. */
    private fun <T> setting(name: String, default: T, read: (String) -> T?, write: (T) -> String): Setting<T> =
        Setting("setting:$name", default, read, write, dao, scope).also { all += it }
}

/** One setting: its [value] now and at every change, saved whenever it is [set]. */
class Setting<T> internal constructor(
    private val key: String,
    default: T,
    private val read: (String) -> T?,
    private val write: (T) -> String,
    private val dao: KeyValueDao,
    private val scope: CoroutineScope,
) {
    private val current = MutableStateFlow(default)
    val value: StateFlow<T> = current.asStateFlow()
    private val saving = Mutex()

    /** Takes effect at once; saved in the background. */
    fun set(value: T) {
        current.value = value
        scope.launch {
            saving.withLock {
                try {
                    dao.put(KeyValueEntity(key, write(current.value))) // the latest value, whichever change saves last
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // It couldn't be saved (a full disk): it holds until the app is closed.
                }
            }
        }
    }

    internal suspend fun load() {
        dao.get(key)?.let(read)?.let { current.value = it }
    }
}
