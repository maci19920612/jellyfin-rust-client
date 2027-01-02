package dev.jellyfinrust.client.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.NativeClipboard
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
import dev.jellyfinrust.client.BuildInfo
import dev.jellyfinrust.client.api.SystemInfo
import dev.jellyfinrust.client.platform.loadJvmBuildInfo
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.settings.SettingsStore
import dev.jellyfinrust.client.testing.FakeKeyValueDao
import dev.jellyfinrust.client.ui.components.LocalContentInsets
import dev.jellyfinrust.client.ui.navigation.Route
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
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
        check(listOf("settings.afterEpisode", "settings.experimental", "settings.version"))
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
        assertEquals("Experimental", settingsTitle(Route.ExperimentalSettings))
        for (other in listOf(Route.Home, Route.Downloads, Route.Movie("m1"), Route.Player("m1"))) assertEquals(null, settingsTitle(other))
    }

    @Test
    fun theVersionRowShowsCleanDirtyAndUnknownBuilds() = runComposeUiTest {
        var build by mutableStateOf(BuildInfo("abc1234", dirty = false))
        setContent {
            JellyfinTheme {
                SettingsScreen(settings, buildInfo = build, appVersion = "1.0.0", onOpen = {})
            }
        }
        val row = onNodeWithTag("settings.version")
        row.assertTextEquals("Version", "1.0.0 (abc1234)")
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        build = BuildInfo("abc1234", dirty = true)
        row.assertTextEquals("Version", "1.0.0 (abc1234-dirty)")

        build = BuildInfo()
        row.assertTextEquals("Version", "1.0.0 (unknown)")
    }

    @Test
    fun clickingTheVersionRowCopiesTheReportAndShowsFeedback() = runComposeUiTest {
        val clipboard = FakeClipboard()
        setContent {
            JellyfinTheme {
                CompositionLocalProvider(LocalClipboard provides clipboard) {
                    SettingsScreen(
                        settings,
                        buildInfo = BuildInfo("abc1234", dirty = true),
                        appVersion = "1.0.0",
                        onOpen = {},
                    )
                }
            }
        }
        onNodeWithTag("settings.version.copied", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("settings.version").performClick()
        waitUntil { clipboard.lastText != null }
        assertEquals("Jellyfin Rust 1.0.0 (abc1234-dirty)", clipboard.lastText)
        onNodeWithTag("settings.version.copied", useUnmergedTree = true).assertExists()
        onNodeWithText("1.0.0 (abc1234-dirty)", useUnmergedTree = true).assertExists()
        mainClock.advanceTimeBy(2_100)
        waitForIdle()
        onNodeWithTag("settings.version.copied", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun theVersionRowShowsAndCopiesServerCommitOnlyWhenPresent() = runComposeUiTest {
        val clipboard = FakeClipboard()
        var server by mutableStateOf<SystemInfo?>(null)
        setContent {
            JellyfinTheme {
                CompositionLocalProvider(LocalClipboard provides clipboard) {
                    SettingsScreen(
                        settings,
                        buildInfo = BuildInfo("abc1234", dirty = false),
                        serverInfo = server,
                        appVersion = "1.0.0",
                        onOpen = {},
                    )
                }
            }
        }
        val row = onNodeWithTag("settings.version")
        row.assertTextEquals("Version", "1.0.0 (abc1234)")

        server = SystemInfo(version = "10.11.0") // older server with no BuildCommit
        row.assertTextEquals("Version", "1.0.0 (abc1234)")

        server = SystemInfo(version = "12.4.0", buildCommit = "def5678", buildDirty = true)
        row.assertTextEquals("Version", "1.0.0 (abc1234)", "Server 12.4.0 (def5678-dirty)")
        row.performClick()
        waitUntil { clipboard.lastText != null }
        assertEquals("Jellyfin Rust 1.0.0 (abc1234)\nServer 12.4.0 (def5678-dirty)", clipboard.lastText)
    }

    @Test
    fun theVersionRowCopiesWithTheKeyboard() = runComposeUiTest {
        val clipboard = FakeClipboard()
        setContent {
            JellyfinTheme {
                CompositionLocalProvider(LocalClipboard provides clipboard) {
                    SettingsScreen(
                        settings,
                        buildInfo = BuildInfo("abc1234", dirty = false),
                        appVersion = "1.0.0",
                        onOpen = {},
                    )
                }
            }
        }
        onNodeWithTag("settings.version").requestFocus().performKeyInput { pressKey(Key.Enter) }
        waitUntil { clipboard.lastText != null }
        assertEquals("Jellyfin Rust 1.0.0 (abc1234)", clipboard.lastText)
    }

    @Test
    fun thePackagedBuildInfoResourceLoads() {
        val resource = assertNotNull(BuildInfo::class.java.getResource("/build-info.properties"), "the build wrote no build-info.properties")
        val written = resource.openStream().use { stream -> Properties().apply { load(stream) } }
        assertEquals(setOf("commit", "dirty"), written.stringPropertyNames())
        assertEquals(BuildInfo(written.getProperty("commit"), written.getProperty("dirty").toBooleanStrict()), loadJvmBuildInfo())
    }
}

private class FakeClipboard : Clipboard {
    var lastText: String? = null

    override suspend fun getClipEntry(): ClipEntry? = null

    @OptIn(ExperimentalComposeUiApi::class)
    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        val transferable = clipEntry?.nativeClipEntry as? Transferable
        lastText = transferable?.getTransferData(DataFlavor.stringFlavor) as? String
    }

    @Deprecated("Overrides deprecated interface property")
    override val nativeClipboard: NativeClipboard
        get() = error("unused")
}
