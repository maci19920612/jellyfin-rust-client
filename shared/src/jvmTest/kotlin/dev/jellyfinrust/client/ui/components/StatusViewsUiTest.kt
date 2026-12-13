package dev.jellyfinrust.client.ui.components

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class StatusViewsUiTest {
    @Test
    fun loadingShowsTheWebClientsSpinner() = runComposeUiTest {
        setContent { JellyfinTheme { LoadableContent<Unit>(Loadable.Loading, onRetry = {}) {} } }
        onNodeWithTag("loading").assertIsDisplayed()
        // jf-web .jf-page-spinner: 52px, read as busy (an indeterminate progress bar).
        onNodeWithTag("loading.spinner")
            .assertWidthIsEqualTo(52.dp)
            .assertHeightIsEqualTo(52.dp)
            .assert(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
    }
}
