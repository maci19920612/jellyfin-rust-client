package dev.jellyfinrust.client.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dev.jellyfinrust.client.playback.SegmentAction
import dev.jellyfinrust.client.playback.SegmentKind
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.settings.SettingsStore
import dev.jellyfinrust.client.ui.navigation.Route
import dev.jellyfinrust.client.ui.theme.AppIcons

/** The name of a settings screen, for the bar above it; null for any other route. */
fun settingsTitle(route: Route): String? = when (route) {
    Route.Settings -> "Settings"
    Route.AfterEpisodeSetting -> AFTER_EPISODE_TITLE
    Route.SkipSettings -> SKIP_TITLE
    is Route.SkipSetting -> route.kind.title
    Route.ExperimentalSettings -> EXPERIMENTAL_TITLE
    else -> null
}

/**
 * Every setting of the app. Each is a row that says what it is set to and opens the setting's own screen; the experimental ones share a row and a screen.
 * Without [platformHasOverscroll] (desktop) that row isn't shown: the only setting behind it would change nothing.
 */
@Composable
fun SettingsScreen(settings: SettingsStore, platformHasOverscroll: Boolean = true, onOpen: (Route.SettingDetails) -> Unit) {
    val afterEpisode by settings.afterEpisode.value.collectAsState()
    SettingsPage("screen.settings") {
        SettingRow(
            AppIcons.SkipNext,
            title = AFTER_EPISODE_TITLE,
            value = AFTER_EPISODE_OPTIONS.first { it.value == afterEpisode }.label,
            tag = "settings.afterEpisode",
            onClick = { onOpen(Route.AfterEpisodeSetting) },
        )
        SettingRow(
            AppIcons.FastForward,
            title = SKIP_TITLE,
            value = "What the player does with intros, credits, recaps, previews and commercials",
            tag = "settings.skip",
            onClick = { onOpen(Route.SkipSettings) },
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

/** The screen that a row of [SettingsScreen] opens, or ([onOpen]) a row of such a screen. A change takes effect at once; there is nothing to save. */
@Composable
fun SettingDetailsScreen(route: Route.SettingDetails, settings: SettingsStore, onOpen: (Route.SettingDetails) -> Unit = {}) = when (route) {
    Route.AfterEpisodeSetting -> {
        val afterEpisode by settings.afterEpisode.value.collectAsState()
        ChoiceSettingScreen("settings.afterEpisode", AFTER_EPISODE_OPTIONS, afterEpisode, settings.afterEpisode::set)
    }
    Route.SkipSettings -> SettingsPage("screen.settings.skip") {
        for (kind in SegmentKind.entries) {
            val action by settings.segmentAction(kind).value.collectAsState()
            SettingRow(
                icon = null,
                title = kind.title,
                value = SKIP_OPTIONS.first { it.value == action }.label,
                tag = "settings.skip.$kind",
                onClick = { onOpen(Route.SkipSetting(kind)) },
            )
        }
    }
    is Route.SkipSetting -> {
        val setting = settings.segmentAction(route.kind)
        val action by setting.value.collectAsState()
        ChoiceSettingScreen("settings.skip.${route.kind}", SKIP_OPTIONS, action, setting::set)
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
private const val SKIP_TITLE = "Skip intros and credits"
private const val EXPERIMENTAL_TITLE = "Experimental"

private val AFTER_EPISODE_OPTIONS = listOf(
    SettingOption(AfterEpisode.PlayNext, "Play next automatically"),
    SettingOption(AfterEpisode.Ask, "Ask", "A question shows, and the screen can turn off while it is open"),
    SettingOption(AfterEpisode.Exit, "Exit the player", "Also when there is a next episode"),
)

private val SKIP_OPTIONS = listOf(
    SettingOption(SegmentAction.Button, "Show a button", "It skips when it is pressed, as the S key does"),
    SettingOption(SegmentAction.Skip, "Skip automatically", "Once; after going back into it there is a button"),
    SettingOption(SegmentAction.Nothing, "Do nothing"),
)

private val SegmentKind.title: String get() = when (this) {
    SegmentKind.Intro -> "Intros"
    SegmentKind.Credits -> "Credits"
    SegmentKind.Recap -> "Recaps"
    SegmentKind.Preview -> "Previews"
    SegmentKind.Commercial -> "Commercials"
}
