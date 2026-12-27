package dev.jellyfinrust.client.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.settings.SettingsStore
import dev.jellyfinrust.client.ui.components.contentPadding

/**
 * Every setting of the app, in sections. A change takes effect at once; there is nothing to save.
 * Without [platformHasOverscroll] (desktop) the setting for it isn't shown: it would change nothing.
 */
@Composable
fun SettingsScreen(settings: SettingsStore, platformHasOverscroll: Boolean = true) {
    val afterEpisode by settings.afterEpisode.value.collectAsState()
    val overscrollEffects by settings.overscrollEffects.value.collectAsState()
    Column(
        Modifier.fillMaxSize().testTag("screen.settings").verticalScroll(rememberScrollState())
            .padding(contentPadding(PaddingValues(horizontal = 24.dp, vertical = 16.dp))),
    ) {
        // Not wider than reads well, also in a large window.
        Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Text("Settings", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
            SettingsSection("Playback") {
                ChoiceSetting(
                    title = "When an episode ends",
                    tag = "settings.afterEpisode",
                    options = AFTER_EPISODE_OPTIONS,
                    selected = afterEpisode,
                    onSelect = settings.afterEpisode::set,
                )
            }
            if (platformHasOverscroll) {
                SettingsSection("Experimental") {
                    SwitchSetting(
                        title = "Overscroll effects",
                        detail = "Lists stretch, glow or bounce when they are pulled past their end",
                        tag = "settings.overscrollEffects",
                        checked = overscrollEffects,
                        onChange = settings.overscrollEffects::set,
                    )
                }
            }
        }
    }
}

private val AFTER_EPISODE_OPTIONS = listOf(
    SettingOption(AfterEpisode.PlayNext, "Play next automatically"),
    SettingOption(AfterEpisode.Ask, "Ask", "A question shows, and the screen can turn off while it is open"),
    SettingOption(AfterEpisode.Exit, "Exit the player", "Also when there is a next episode"),
)
