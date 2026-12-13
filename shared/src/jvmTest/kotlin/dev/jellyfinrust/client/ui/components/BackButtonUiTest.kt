package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class BackButtonUiTest {
    @Test
    fun mouseClickReachesButtonAboveScrollingContent() = runComposeUiTest {
        var backs = 0
        setContent {
            JellyfinTheme {
                Box(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { repeat(50) { Text("Row $it") } }
                    BackButton({ backs++ }, Modifier.align(Alignment.TopStart))
                }
            }
        }
        onNodeWithTag("nav.back").performMouseInput { click() }
        assertEquals(1, backs)
    }
}
