package dev.jellyfinrust.client.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.settings.BatterySaverMode
import dev.jellyfinrust.client.settings.SettingsStore
import dev.jellyfinrust.client.ui.navigation.Route
import dev.jellyfinrust.client.ui.theme.AppIcons

/** The name of a settings screen, for the bar above it; null for any other route. */
fun settingsTitle(route: Route): String? = when (route) {
    Route.Settings -> "Settings"
    Route.AfterEpisodeSetting -> AFTER_EPISODE_TITLE
    Route.BatterySaverSetting -> BATTERY_SAVER_TITLE
    Route.ExperimentalSettings -> EXPERIMENTAL_TITLE
    else -> null
}

/**
 * Every setting of the app. Each is a row that says what it is set to and opens the setting's own screen; the experimental ones share a row and a screen.
 * Without [platformHasOverscroll] (desktop) that row isn't shown: the only setting behind it would change nothing.
 */
@Composable
fun SettingsScreen(
    settings: SettingsStore,
    platformHasOverscroll: Boolean = true,
    systemBatterySaver: Boolean = false,
    onOpen: (Route.SettingDetails) -> Unit,
) {
    val afterEpisode by settings.afterEpisode.value.collectAsState()
    val batterySaverMode by settings.batterySaverMode.value.collectAsState()
    SettingsPage("screen.settings") {
        SettingRow(
            AppIcons.SkipNext,
            title = AFTER_EPISODE_TITLE,
            value = AFTER_EPISODE_OPTIONS.first { it.value == afterEpisode }.label,
            tag = "settings.afterEpisode",
            onClick = { onOpen(Route.AfterEpisodeSetting) },
        )
        SettingRow(
            AppIcons.BatterySaver,
            title = BATTERY_SAVER_TITLE,
            value = batterySaverRowValue(batterySaverMode, systemBatterySaver),
            tag = "settings.batterySaver",
            onClick = { onOpen(Route.BatterySaverSetting) },
        )
        if (platformHasOverscroll) {
            SettingRow(
                AppIcons.Science,
                title = EXPERIMENTAL_TITLE,
                value = "Features that are still being tried out",
                tag = "settings.experimental",
                onClick = { onOpen(Route.ExperimentalSettings) },
            )
        }
    }
}

/** The screen that a row of [SettingsScreen] opens. A change takes effect at once; there is nothing to save. */
@Composable
fun SettingDetailsScreen(
    route: Route.SettingDetails,
    settings: SettingsStore,
    systemBatterySaver: Boolean = false,
) = when (route) {
    Route.AfterEpisodeSetting -> {
        val afterEpisode by settings.afterEpisode.value.collectAsState()
        ChoiceSettingScreen("settings.afterEpisode", AFTER_EPISODE_OPTIONS, afterEpisode, settings.afterEpisode::set)
    }
    Route.BatterySaverSetting -> {
        val batterySaverMode by settings.batterySaverMode.value.collectAsState()
        ChoiceSettingScreen(
            "settings.batterySaver",
            batterySaverOptions(systemBatterySaver),
            batterySaverMode,
            settings.batterySaverMode::set,
        )
    }
    Route.ExperimentalSettings -> {
        val overscrollEffects by settings.overscrollEffects.value.collectAsState()
        SettingsPage("screen.settings.experimental") {
            SwitchRow(
                title = "Overscroll effects",
                detail = "Lists stretch, glow or bounce when they are pulled past their end",
                tag = "settings.overscrollEffects",
                checked = overscrollEffects,
                onChange = settings.overscrollEffects::set,
            )
        }
    }
}

private const val AFTER_EPISODE_TITLE = "When an episode ends"
private const val BATTERY_SAVER_TITLE = "Battery saver"
private const val EXPERIMENTAL_TITLE = "Experimental"

private fun batterySaverRowValue(mode: BatterySaverMode, systemBatterySaver: Boolean): String = when (mode) {
    BatterySaverMode.FollowSystem -> "Follow the system (${if (systemBatterySaver) "On" else "Off"})"
    BatterySaverMode.On -> "On"
    BatterySaverMode.Off -> "Off"
}

private val AFTER_EPISODE_OPTIONS = listOf(
    SettingOption(AfterEpisode.PlayNext, "Play next automatically"),
    SettingOption(AfterEpisode.Ask, "Ask", "A question shows, and the screen can turn off while it is open"),
    SettingOption(AfterEpisode.Exit, "Exit the player", "Also when there is a next episode"),
)

private fun batterySaverOptions(systemBatterySaver: Boolean) = listOf(
    SettingOption(
        BatterySaverMode.FollowSystem,
        "Follow the system",
        "The device's battery saver is ${if (systemBatterySaver) "on" else "off"} now",
    ),
    SettingOption(
        BatterySaverMode.On,
        "On",
        "Reports the position and saves the library for offline use less often, and loads seek previews only when you seek",
    ),
    SettingOption(
        BatterySaverMode.Off,
        "Off",
        "Also while the device saves battery",
    ),
)
