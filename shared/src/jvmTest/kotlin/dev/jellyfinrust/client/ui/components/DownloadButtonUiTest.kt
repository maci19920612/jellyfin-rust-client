package dev.jellyfinrust.client.ui.components

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.ComposeUiTest
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.testing.downloadRow
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.download.DownloadManager
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class DownloadButtonUiTest {
    private val calls = mutableListOf<String>()

    private fun ComposeUiTest.show(entity: DownloadEntity?, compact: Boolean = false) = setContent {
        JellyfinTheme {
            DownloadButton(
                "m1", entity,
                onDownload = { calls += "download" }, onPause = { calls += "pause" },
                onResume = { calls += "resume" }, onCancel = { calls += "cancel" }, onDelete = { calls += "delete" }, compact = compact,
            )
        }
    }

    @Test
    fun notDownloadedOffersDownload() = runComposeUiTest {
        show(null)
        onNodeWithTag("download.m1.start").assertTextContains("Download").performClick()
        assertEquals(listOf("download"), calls)
    }

    @Test
    fun queuedCanBeCancelled() = runComposeUiTest {
        show(downloadRow("m1", DownloadState.Queued))
        onNodeWithText("Queued").assertExists()
        onNodeWithTag("download.m1.cancel").performClick()
        assertEquals(listOf("cancel"), calls)
    }

    @Test
    fun downloadingShowsPercentAndPauses() = runComposeUiTest {
        show(downloadRow("m1", DownloadState.Downloading, done = 450))
        onNodeWithText("45%").assertExists()
        onNodeWithTag("download.m1.progress").assertExists()
        onNodeWithTag("download.m1.pause").performClick()
        onNodeWithTag("download.m1.cancel").performClick()
        assertEquals(listOf("pause", "cancel"), calls)
    }

    @Test
    fun pausedShowsPercentAndResumes() = runComposeUiTest {
        show(downloadRow("m1", DownloadState.Paused, done = 450))
        onNodeWithText("Paused 45%").assertExists()
        onNodeWithTag("download.m1.resume").performClick()
        onNodeWithTag("download.m1.cancel").performClick()
        assertEquals(listOf("resume", "cancel"), calls)
    }

    @Test
    fun doneCanBeDeleted() = runComposeUiTest {
        show(downloadRow("m1", DownloadState.Done, done = 1_000))
        onNodeWithText("Downloaded").assertExists()
        onNodeWithTag("download.m1.delete").performClick()
        assertEquals(listOf("delete"), calls)
    }

    @Test
    fun failedShowsTheErrorAndRetries() = runComposeUiTest {
        show(downloadRow("m1", DownloadState.Failed, error = "Not enough space"))
        onNodeWithText("Not enough space").assertExists()
        onNodeWithTag("download.m1.retry").performClick()
        onNodeWithTag("download.m1.cancel").performClick()
        assertEquals(listOf("resume", "cancel"), calls)
    }

    @Test
    fun aFailedDeleteOffersDeleteAgainNotRetry() = runComposeUiTest {
        show(downloadRow("m1", DownloadState.Failed, error = DownloadManager.CANT_DELETE))
        onNodeWithText(DownloadManager.CANT_DELETE).assertExists()
        onNodeWithTag("download.m1.retry").assertDoesNotExist()
        onNodeWithTag("download.m1.resume").assertDoesNotExist()
        onNodeWithTag("download.m1.delete").performClick()
        assertEquals(listOf("delete"), calls)
    }

    @Test
    fun aFailedDeleteInAListOffersOnlyDeleteAgain() = runComposeUiTest {
        setContent {
            JellyfinTheme {
                DownloadButton(
                    "m1", downloadRow("m1", DownloadState.Failed, error = DownloadManager.CANT_DELETE),
                    onDownload = {}, onPause = {}, onResume = { calls += "resume" }, onCancel = { calls += "cancel" }, onDelete = { calls += "delete" }, actionsOnly = true,
                )
            }
        }
        onNodeWithTag("download.m1.retry").assertDoesNotExist()
        onNodeWithTag("download.m1.delete").performClick()
        assertEquals(listOf("delete"), calls)
    }

    @Test
    fun compactStillShowsProgressAndActions() = runComposeUiTest {
        show(downloadRow("m1", DownloadState.Downloading, done = 450), compact = true)
        onNodeWithText("45%").assertExists()
        onNodeWithTag("download.m1.pause").performClick()
        assertEquals(listOf("pause"), calls)
    }

    @Test
    fun compactNotDownloadedIsAnIconButton() = runComposeUiTest {
        show(null, compact = true)
        onNodeWithTag("download.m1.start").performClick()
        assertEquals(listOf("download"), calls)
    }

    @Test
    fun actionsOnlyLeavesOutTheStatus() = runComposeUiTest {
        setContent {
            JellyfinTheme {
                DownloadButton(
                    "m1", downloadRow("m1", DownloadState.Paused, done = 450),
                    onDownload = {}, onPause = {}, onResume = { calls += "resume" }, onCancel = {}, onDelete = {}, actionsOnly = true,
                )
            }
        }
        onNodeWithText("Paused", substring = true).assertDoesNotExist()
        onNodeWithTag("download.m1.resume").performClick()
        assertEquals(listOf("resume"), calls)
    }

    @Test
    fun unknownSizeShowsNoPercent() = runComposeUiTest {
        show(downloadRow("m1", DownloadState.Downloading, done = 450, total = 0))
        onNodeWithText("Downloading").assertExists()
    }

    @Test
    fun groupOffersDownloadWhenNothingIsDownloaded() = runComposeUiTest {
        setContent { JellyfinTheme { GroupDownloadButton("Download season", emptyList(), 2, { calls += "all" }, { calls += "deleteAll" }, "download.season") } }
        onNodeWithTag("download.season.start").assertTextContains("Download season").performClick()
        assertEquals(listOf("all"), calls)
    }

    @Test
    fun groupShowsCountWhenPartial() = runComposeUiTest {
        val rows = listOf(downloadRow("e1", DownloadState.Done), downloadRow("e2", DownloadState.Queued))
        setContent { JellyfinTheme { GroupDownloadButton("Download season", rows, 3, { calls += "all" }, { calls += "deleteAll" }, "download.season") } }
        onNodeWithText("1/3 downloaded").assertExists()
        onNodeWithTag("download.season.start").performClick()
        assertEquals(listOf("all"), calls)
    }

    @Test
    fun groupOffersDeleteWhenComplete() = runComposeUiTest {
        val rows = listOf(downloadRow("e1", DownloadState.Done), downloadRow("e2", DownloadState.Done))
        setContent { JellyfinTheme { GroupDownloadButton("Download season", rows, 2, { calls += "all" }, { calls += "deleteAll" }, "download.season") } }
        onNodeWithTag("download.season.delete").assertTextContains("Delete downloads").performClick()
        assertEquals(listOf("deleteAll"), calls)
    }
}
