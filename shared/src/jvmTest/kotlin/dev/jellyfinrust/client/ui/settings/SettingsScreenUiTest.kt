package dev.jellyfinrust.client.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.settings.SettingsStore
import dev.jellyfinrust.client.testing.FakeKeyValueDao
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class SettingsScreenUiTest {
    private val settings = SettingsStore(FakeKeyValueDao(), CoroutineScope(Job()))

    private fun tag(choice: AfterEpisode) = "settings.afterEpisode.$choice"

    @Test
    fun oneOfTheThreeChoicesIsSelected() = runComposeUiTest {
        setContent { JellyfinTheme { SettingsScreen(settings) } }
        onNodeWithText("When an episode ends").assertExists()
        for (choice in listOf(AfterEpisode.PlayNext, AfterEpisode.Ask, AfterEpisode.Exit, AfterEpisode.PlayNext)) {
            onNodeWithTag(tag(choice)).performClick()
            assertEquals(choice, settings.afterEpisode.value.value)
            for (other in AfterEpisode.entries) onNodeWithTag(tag(other)).run { if (other == choice) assertIsSelected() else assertIsNotSelected() }
        }
    }

    @Test
    fun aChangeMadeElsewhereShowsAtOnce() = runComposeUiTest {
        setContent { JellyfinTheme { SettingsScreen(settings) } }
        runOnIdle { settings.afterEpisode.set(AfterEpisode.Exit) }
        onNodeWithTag(tag(AfterEpisode.Exit)).assertIsSelected()
    }

    @Test
    fun aChoiceIsMadeWithTheKeyboardAndReadOutAsARadioButton() = runComposeUiTest {
        setContent { JellyfinTheme { SettingsScreen(settings) } }
        val ask = onNodeWithTag(tag(AfterEpisode.Ask))
        ask.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        ask.requestFocus()
        ask.performKeyInput { pressKey(Key.Enter) }
        ask.assertIsSelected()
    }

    @Test
    fun inAWideWindowTheOptionsStayNarrow() = runComposeUiTest {
        setContent { JellyfinTheme { Box(Modifier.requiredSize(1000.dp, 600.dp)) { SettingsScreen(settings) } } }
        assertEquals(640.dp, onNodeWithTag(tag(AfterEpisode.Ask)).getUnclippedBoundsInRoot().let { it.right - it.left })
    }

    @Test
    fun theTitleAndTheSectionsAreHeadings() = runComposeUiTest {
        setContent { JellyfinTheme { SettingsScreen(settings) } }
        for (title in listOf("Settings", "Playback")) onNodeWithText(title).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }
}
