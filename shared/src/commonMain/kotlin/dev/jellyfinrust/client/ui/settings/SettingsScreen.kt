package dev.jellyfinrust.client.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.settings.SettingsStore
import dev.jellyfinrust.client.ui.navigation.Route
import dev.jellyfinrust.client.ui.theme.AppIcons

/** The name of a settings screen, for the bar above it; null for any other route. */
fun settingsTitle(route: Route): String? = when (route) {
    Route.Settings -> "Settings"
    Route.AfterEpisodeSetting -> AFTER_EPISODE_TITLE
    Route.PictureInPictureSetting -> PIP_TITLE
    Route.ExperimentalSettings -> EXPERIMENTAL_TITLE
    else -> null
}

/**
 * Every setting of the app. Each is a row that says what it is set to and opens the setting's own screen; the experimental ones share a row and a screen.
 * Without [platformHasOverscroll] (desktop) that row isn't shown: the only setting behind it would change nothing.
 * Without [platformHasPictureInPicture] (desktop, iOS, or Android devices without PiP) the picture in picture row isn't shown.
 */
@Composable
fun SettingsScreen(
    settings: SettingsStore,
    platformHasOverscroll: Boolean = true,
    platformHasPictureInPicture: Boolean = false,
    onOpen: (Route.SettingDetails) -> Unit,
) {
    val afterEpisode by settings.afterEpisode.value.collectAsState()
    val autoPip by settings.autoPictureInPicture.value.collectAsState()
    SettingsPage("screen.settings") {
        SettingRow(
            AppIcons.SkipNext,
            title = AFTER_EPISODE_TITLE,
            value = AFTER_EPISODE_OPTIONS.first { it.value == afterEpisode }.label,
            tag = "settings.afterEpisode",
            onClick = { onOpen(Route.AfterEpisodeSetting) },
        )
        if (platformHasPictureInPicture) {
            SettingRow(
                AppIcons.PictureInPictureAlt,
                title = PIP_TITLE,
                value = if (autoPip) "On" else "Off",
                tag = "settings.pip",
                onClick = { onOpen(Route.PictureInPictureSetting) },
            )
        }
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
fun SettingDetailsScreen(route: Route.SettingDetails, settings: SettingsStore) = when (route) {
    Route.AfterEpisodeSetting -> {
        val afterEpisode by settings.afterEpisode.value.collectAsState()
        ChoiceSettingScreen("settings.afterEpisode", AFTER_EPISODE_OPTIONS, afterEpisode, settings.afterEpisode::set)
    }
    Route.PictureInPictureSetting -> {
        val autoPip by settings.autoPictureInPicture.value.collectAsState()
        SettingsPage("screen.settings.pip") {
            SwitchRow(
                title = "Enter picture in picture automatically",
                detail = "Keep playing in a small window when you leave the app. You can still enter it from the player when this is off.",
                tag = "settings.autoPictureInPicture",
                checked = autoPip,
                onChange = settings.autoPictureInPicture::set,
            )
        }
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
private const val PIP_TITLE = "Picture in picture"
private const val EXPERIMENTAL_TITLE = "Experimental"

private val AFTER_EPISODE_OPTIONS = listOf(
    SettingOption(AfterEpisode.PlayNext, "Play next automatically"),
    SettingOption(AfterEpisode.Ask, "Ask", "A question shows, and the screen can turn off while it is open"),
    SettingOption(AfterEpisode.Exit, "Exit the player", "Also when there is a next episode"),
)
