package dev.jellyfinrust.client.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboard
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.BuildInfo
import dev.jellyfinrust.client.api.SystemInfo
import dev.jellyfinrust.client.formatVersionReport
import dev.jellyfinrust.client.platform.plainTextClipEntry
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.settings.SettingsStore
import dev.jellyfinrust.client.ui.navigation.Route
import dev.jellyfinrust.client.ui.theme.AppIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The name of a settings screen, for the bar above it; null for any other route. */
fun settingsTitle(route: Route): String? = when (route) {
    Route.Settings -> "Settings"
    Route.AfterEpisodeSetting -> AFTER_EPISODE_TITLE
    Route.ExperimentalSettings -> EXPERIMENTAL_TITLE
    else -> null
}

/**
 * Every setting of the app. Each is a row that says what it is set to and opens the setting's own screen; the experimental ones share a row and a screen.
 * Without [platformHasOverscroll] (desktop) that row isn't shown: the only setting behind it would change nothing.
 * The version row shows the app's version and build commit (plus the server's when reported) and copies them to the clipboard when clicked.
 */
@Composable
fun SettingsScreen(
    settings: SettingsStore,
    platformHasOverscroll: Boolean = true,
    buildInfo: BuildInfo = BuildInfo(),
    serverInfo: SystemInfo? = null,
    appVersion: String = AppInfo.VERSION,
    onOpen: (Route.SettingDetails) -> Unit,
) {
    val afterEpisode by settings.afterEpisode.value.collectAsState()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copyCount by remember { mutableIntStateOf(0) }
    val copied = copyCount > 0
    val serverBuild = serverInfo?.formattedBuild()
    val report = formatVersionReport(appVersion, buildInfo, serverInfo)

    LaunchedEffect(copyCount) {
        if (copyCount > 0) {
            delay(COPIED_FEEDBACK_MS)
            copyCount = 0
        }
    }

    SettingsPage("screen.settings") {
        SettingRow(
            AppIcons.SkipNext,
            title = AFTER_EPISODE_TITLE,
            value = AFTER_EPISODE_OPTIONS.first { it.value == afterEpisode }.label,
            tag = "settings.afterEpisode",
            onClick = { onOpen(Route.AfterEpisodeSetting) },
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
        VersionRow(
            versionText = buildInfo.format(appVersion),
            serverText = serverBuild?.let { "Server $it" },
            copied = copied,
            onCopy = {
                scope.launch {
                    clipboard.setClipEntry(plainTextClipEntry(report))
                    copyCount++
                }
            },
        )
    }
}

/** The screen that a row of [SettingsScreen] opens. A change takes effect at once; there is nothing to save. */
@Composable
fun SettingDetailsScreen(route: Route.SettingDetails, settings: SettingsStore) = when (route) {
    Route.AfterEpisodeSetting -> {
        val afterEpisode by settings.afterEpisode.value.collectAsState()
        ChoiceSettingScreen("settings.afterEpisode", AFTER_EPISODE_OPTIONS, afterEpisode, settings.afterEpisode::set)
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
private const val EXPERIMENTAL_TITLE = "Experimental"
private const val COPIED_FEEDBACK_MS = 2_000L

private val AFTER_EPISODE_OPTIONS = listOf(
    SettingOption(AfterEpisode.PlayNext, "Play next automatically"),
    SettingOption(AfterEpisode.Ask, "Ask", "A question shows, and the screen can turn off while it is open"),
    SettingOption(AfterEpisode.Exit, "Exit the player", "Also when there is a next episode"),
)
