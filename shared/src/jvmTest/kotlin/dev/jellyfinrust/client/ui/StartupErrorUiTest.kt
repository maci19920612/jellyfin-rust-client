package dev.jellyfinrust.client.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class StartupErrorUiTest {
    @Test
    fun showsWhatWentWrongAndWhere() = runComposeUiTest {
        setContent { StartupErrorScreen(dataFolder = "/data/jfr", reason = "attempt to write a readonly database") }
        onNodeWithText("Jellyfin Rust couldn't start").assertExists()
        onNodeWithText("attempt to write a readonly database", substring = true).assertExists()
        onNodeWithText("/data/jfr", substring = true).assertExists()
    }

    @Test
    fun unknownFolderIsLeftOut() = runComposeUiTest {
        setContent { StartupErrorScreen(dataFolder = null, reason = "no Application Support folder") }
        onNodeWithText("It couldn't find a place to keep its data.").assertExists()
        onNodeWithText("no Application Support folder").assertExists()
    }
}
