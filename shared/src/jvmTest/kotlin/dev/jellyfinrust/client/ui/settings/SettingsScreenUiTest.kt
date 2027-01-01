package dev.jellyfinrust.client.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.playback.SegmentAction
import dev.jellyfinrust.client.playback.SegmentKind
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.settings.SettingsStore
import dev.jellyfinrust.client.testing.FakeKeyValueDao
import dev.jellyfinrust.client.ui.components.LocalContentInsets
import dev.jellyfinrust.client.ui.navigation.Route
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

@OptIn(ExperimentalTestApi::class)
class SettingsScreenUiTest {
    private val settings = SettingsStore(FakeKeyValueDao(), CoroutineScope(Job()))

    private fun tag(choice: AfterEpisode) = "settings.afterEpisode.$choice"

    private val pageWidth = 1000.dp

    @Composable
    private fun Details() = JellyfinTheme { SettingDetailsScreen(Route.AfterEpisodeSetting, settings) }

    private fun SemanticsNodeInteraction.bounds() = getUnclippedBoundsInRoot()

    @Test
    fun theRowSaysWhatTheSettingIsSetToAndOpensIt() = runComposeUiTest {
        val opened = mutableListOf<Route>()
        setContent { JellyfinTheme { SettingsScreen(settings, onOpen = { opened += it }) } }
        val row = onNodeWithTag("settings.afterEpisode") // one node: a screen reader says the name with the value
        row.assertTextEquals("When an episode ends", "Play next automatically")
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        runOnIdle { settings.afterEpisode.set(AfterEpisode.Exit) }
        row.assertTextEquals("When an episode ends", "Exit the player")
        row.performClick()
        row.requestFocus()
        row.performKeyInput { pressKey(Key.Enter) }
        assertEquals(listOf<Route>(Route.AfterEpisodeSetting, Route.AfterEpisodeSetting), opened)
    }

    @Test
    fun theChosenOneOfTheThreeHasTheCheckMarkAtItsEnd() = runComposeUiTest {
        setContent { Details() }
        for (choice in listOf(AfterEpisode.PlayNext, AfterEpisode.Ask, AfterEpisode.Exit, AfterEpisode.PlayNext)) {
            onNodeWithTag(tag(choice)).performClick()
            assertEquals(choice, settings.afterEpisode.value.value)
            for (other in AfterEpisode.entries) onNodeWithTag(tag(other)).run { if (other == choice) assertIsSelected() else assertIsNotSelected() }
            val row = onNodeWithTag(tag(choice)).bounds()
            val check = onNodeWithTag("settings.afterEpisode.check", useUnmergedTree = true).bounds() // the only one
            assertTrue(check.top >= row.top && check.bottom <= row.bottom, "$check is not in $row")
            assertEquals(24.dp, row.right - check.right)
        }
    }

    @Test
    fun aChangeMadeElsewhereShowsAtOnce() = runComposeUiTest {
        setContent { Details() }
        runOnIdle { settings.afterEpisode.set(AfterEpisode.Exit) }
        onNodeWithTag(tag(AfterEpisode.Exit)).assertIsSelected()
    }

    @Test
    fun aChoiceIsMadeWithTheKeyboardAndReadOutAsARadioButton() = runComposeUiTest {
        setContent { Details() }
        val ask = onNodeWithTag(tag(AfterEpisode.Ask))
        ask.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        ask.requestFocus()
        ask.performKeyInput { pressKey(Key.Enter) }
        ask.assertIsSelected()
    }

    @Test
    fun theExperimentalRowOpensItsScreen() = runComposeUiTest {
        val opened = mutableListOf<Route>()
        setContent { JellyfinTheme { SettingsScreen(settings, onOpen = { opened += it }) } }
        val row = onNodeWithTag("settings.experimental")
        row.assertTextEquals("Experimental", "Features that are still being tried out")
        assertTrue(row.bounds().top >= onNodeWithTag("settings.afterEpisode").bounds().bottom)
        row.performClick()
        assertEquals(listOf<Route>(Route.ExperimentalSettings), opened)
        onNodeWithTag("settings.overscrollEffects").assertDoesNotExist() // only behind the row
    }

    @Test
    fun overscrollEffectsAreASwitchThatIsOffAtFirst() = runComposeUiTest {
        setContent { JellyfinTheme { SettingDetailsScreen(Route.ExperimentalSettings, settings) } }
        val switch = onNodeWithTag("settings.overscrollEffects")
        switch.assertIsOff()
        switch.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        switch.assert(hasText("Overscroll effects")) // one node: a screen reader says the name with the state
        switch.performClick()
        switch.assertIsOn()
        assertEquals(true, settings.overscrollEffects.value.value)
        switch.requestFocus()
        switch.performKeyInput { pressKey(Key.Enter) }
        switch.assertIsOff()
        assertEquals(false, settings.overscrollEffects.value.value)
    }

    @Test
    fun whereThePlatformHasNoOverscrollEffectThereIsNoExperimentalRow() = runComposeUiTest {
        setContent { JellyfinTheme { SettingsScreen(settings, platformHasOverscroll = false, onOpen = {}) } }
        onNodeWithTag("settings.afterEpisode").assertExists()
        onNodeWithTag("settings.experimental").assertDoesNotExist()
    }

    @Test
    fun rowsAreAsWideAsTheScreenWithALineAboveBetweenAndBelowThem() = runComposeUiTest {
        var details by mutableStateOf(true)
        setContent { Box(Modifier.requiredSize(pageWidth, 600.dp)) { if (details) Details() else JellyfinTheme { SettingsScreen(settings, onOpen = {}) } } }
        fun check(tags: List<String>) {
            val rows = tags.map { onNodeWithTag(it).bounds() }.sortedBy { it.top }
            val lines = onAllNodesWithTag("settings.divider").run { assertCountEquals(rows.size + 1); List(rows.size + 1) { get(it).bounds() } }
            for (part in rows + lines) assertEquals(pageWidth, part.right - part.left)
            rows.forEachIndexed { i, row -> assertTrue(lines[i].bottom <= row.top && row.bottom <= lines[i + 1].top, "$row is not between two lines") }
        }
        check(AfterEpisode.entries.map(::tag))
        details = false
        check(listOf("settings.afterEpisode", "settings.skip", "settings.experimental"))
    }

    @Test
    fun theRowsTextKeepsClearOfACutoutWhileTheRowReachesTheEdge() = runComposeUiTest {
        setContent {
            JellyfinTheme {
                CompositionLocalProvider(LocalContentInsets provides PaddingValues(start = 40.dp, end = 30.dp)) {
                    Box(Modifier.requiredSize(pageWidth, 600.dp)) { SettingDetailsScreen(Route.AfterEpisodeSetting, settings) }
                }
            }
        }
        val row = onNodeWithTag(tag(AfterEpisode.PlayNext)).bounds()
        assertEquals(pageWidth, row.right - row.left)
        assertEquals(64.dp, onNodeWithText("Play next automatically", useUnmergedTree = true).bounds().left - row.left)
        assertEquals(54.dp, row.right - onNodeWithTag("settings.afterEpisode.check", useUnmergedTree = true).bounds().right)
    }

    @Test
    fun onlyTheSettingsScreensHaveANameForTheBar() {
        assertEquals("Settings", settingsTitle(Route.Settings))
        assertEquals("When an episode ends", settingsTitle(Route.AfterEpisodeSetting))
        assertEquals("Skip intros and credits", settingsTitle(Route.SkipSettings))
        assertEquals(listOf("Intros", "Credits", "Recaps", "Previews", "Commercials"), SegmentKind.entries.map { settingsTitle(Route.SkipSetting(it)) })
        assertEquals("Experimental", settingsTitle(Route.ExperimentalSettings))
        for (other in listOf(Route.Home, Route.Downloads, Route.Movie("m1"), Route.Player("m1"))) assertEquals(null, settingsTitle(other))
    }

    @Test
    fun theSkipRowOpensARowForEachKindThatSaysWhatItIsSetTo() = runComposeUiTest {
        val opened = mutableListOf<Route>()
        var details by mutableStateOf(false)
        setContent { JellyfinTheme { if (details) SettingDetailsScreen(Route.SkipSettings, settings, onOpen = { opened += it }) else SettingsScreen(settings, onOpen = { opened += it }) } }
        onNodeWithTag("settings.skip").performClick()
        details = true
        waitForIdle()
        val at = mapOf(SegmentKind.Intro to "Show a button", SegmentKind.Credits to "Show a button", SegmentKind.Recap to "Do nothing", SegmentKind.Preview to "Do nothing", SegmentKind.Commercial to "Do nothing")
        val names = listOf("Intros", "Credits", "Recaps", "Previews", "Commercials")
        SegmentKind.entries.forEachIndexed { i, kind -> onNodeWithTag("settings.skip.$kind").assertTextEquals(names[i], at.getValue(kind)) }
        runOnIdle { settings.segmentAction(SegmentKind.Recap).set(SegmentAction.Skip) }
        onNodeWithTag("settings.skip.Recap").assertTextEquals("Recaps", "Skip automatically")
        onNodeWithTag("settings.skip.Recap").performClick()
        assertEquals(listOf<Route>(Route.SkipSettings, Route.SkipSetting(SegmentKind.Recap)), opened)
    }

    @Test
    fun aKindHasThreeChoicesOfItsOwn() = runComposeUiTest {
        setContent { JellyfinTheme { SettingDetailsScreen(Route.SkipSetting(SegmentKind.Intro), settings) } }
        onNodeWithTag("settings.skip.Intro.Button").assertIsSelected()
        for (action in listOf(SegmentAction.Skip, SegmentAction.Nothing, SegmentAction.Button)) {
            val row = onNodeWithTag("settings.skip.Intro.$action")
            row.requestFocus()
            row.performKeyInput { pressKey(Key.Enter) }
            row.assertIsSelected()
            assertEquals(action, settings.segmentAction(SegmentKind.Intro).value.value)
            assertEquals(SegmentAction.Button, settings.segmentAction(SegmentKind.Credits).value.value)
        }
    }
}
