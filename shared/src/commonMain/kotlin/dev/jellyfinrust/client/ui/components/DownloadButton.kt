package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.download.DownloadManager
import dev.jellyfinrust.client.ui.theme.AppIcons

/** Whole percent downloaded, or null when the size isn't known. */
fun downloadPercent(entity: DownloadEntity): Int? =
    if (entity.expectedBytes > 0) (entity.downloadedBytes * 100 / entity.expectedBytes).toInt().coerceIn(0, 100) else null

/**
 * One item's download control: Download, then Queued, a progress ring with pause, Paused, and
 * Downloaded with delete; a failure shows its reason with Retry. [compact] fits an episode row;
 * [actionsOnly] leaves out the status, for lists that show it themselves.
 * Tagged `download.<itemId>`, with `.start`, `.pause`, `.resume`, `.retry`, `.cancel` and `.delete`.
 */
@Composable
fun DownloadButton(
    itemId: String,
    entity: DownloadEntity?,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    /** Of a download that isn't finished: must leave one that has finished since this was drawn. */
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    compact: Boolean = false,
    actionsOnly: Boolean = false,
) {
    val tag = "download.$itemId"
    val small = compact || actionsOnly
    val status = !actionsOnly
    Row(
        Modifier.testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(if (small) 0.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val percent = entity?.let(::downloadPercent)
        when (entity?.state) {
            null -> if (small) {
                Action(AppIcons.Download, "Download", "$tag.start", onDownload)
            } else {
                FilledTonalButton(onClick = onDownload, modifier = Modifier.testTag("$tag.start")) {
                    Icon(AppIcons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("Download", modifier = Modifier.padding(start = 8.dp))
                }
            }
            DownloadState.Queued -> {
                if (status) Status("Queued")
                Action(Icons.Filled.Close, "Cancel download", "$tag.cancel", onCancel)
            }
            DownloadState.Downloading -> {
                if (!status) {
                    // the list shows the progress
                } else if (percent != null) {
                    CircularProgressIndicator(
                        progress = { percent / 100f },
                        modifier = Modifier.size(18.dp).testTag("$tag.progress"),
                        strokeWidth = 2.dp,
                    )
                    Status("$percent%", Modifier.padding(start = 6.dp))
                } else {
                    CircularProgressIndicator(Modifier.size(18.dp).testTag("$tag.progress"), strokeWidth = 2.dp)
                    if (!compact) Status("Downloading", Modifier.padding(start = 6.dp))
                }
                Action(AppIcons.Pause, "Pause download", "$tag.pause", onPause)
                Action(Icons.Filled.Close, "Cancel download", "$tag.cancel", onCancel)
            }
            DownloadState.Paused -> {
                if (status) Status(if (compact || percent == null) "Paused" else "Paused $percent%")
                Action(AppIcons.Download, "Resume download", "$tag.resume", onResume)
                Action(Icons.Filled.Close, "Cancel download", "$tag.cancel", onCancel)
            }
            DownloadState.Done -> {
                if (status) Icon(AppIcons.DownloadDone, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                if (!small) Status("Downloaded", Modifier.padding(start = 4.dp))
                Action(Icons.Filled.Delete, "Delete download", "$tag.delete", onDelete)
            }
            DownloadState.Failed -> if (entity.error == DownloadManager.CANT_DELETE) {
                // The user wants this gone: the way on is to delete again, never to download it again.
                if (small) {
                    if (status) Status("Not deleted", color = MaterialTheme.colorScheme.error)
                    Action(Icons.Filled.Delete, "Delete again: ${entity.error}", "$tag.delete", onDelete)
                } else {
                    Text(
                        entity.error, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.widthIn(max = 260.dp),
                    )
                    TextButton(onClick = onDelete, modifier = Modifier.testTag("$tag.delete")) { Text("Delete again") }
                }
            } else {
                val reason = entity.error ?: "Download failed"
                if (small) {
                    if (status) Status("Failed", color = MaterialTheme.colorScheme.error)
                    Action(Icons.Filled.Refresh, "Retry download: $reason", "$tag.retry", onResume)
                } else {
                    Text(
                        reason, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.widthIn(max = 260.dp),
                    )
                    TextButton(onClick = onResume, modifier = Modifier.testTag("$tag.retry")) { Text("Retry") }
                }
                Action(Icons.Filled.Close, "Cancel download", "$tag.cancel", onCancel)
            }
        }
    }
}

/**
 * Download every episode of a season or series ([label]), with `k/n downloaded` while partial,
 * and "Delete downloads" once all [total] episodes are downloaded. Tagged `[tag].start` and `[tag].delete`.
 */
@Composable
fun GroupDownloadButton(
    label: String,
    entities: List<DownloadEntity>,
    total: Int,
    onDownloadAll: () -> Unit,
    onDeleteAll: () -> Unit,
    tag: String = "download.group",
) {
    val done = entities.count { it.state == DownloadState.Done }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (total > 0 && done >= total) {
            OutlinedButton(onClick = onDeleteAll, modifier = Modifier.testTag("$tag.delete")) {
                Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("Delete downloads", modifier = Modifier.padding(start = 8.dp))
            }
        } else {
            FilledTonalButton(onClick = onDownloadAll, modifier = Modifier.testTag("$tag.start")) {
                Icon(AppIcons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(label, modifier = Modifier.padding(start = 8.dp))
            }
            if (entities.isNotEmpty()) Status("$done/${maxOf(total, entities.size)} downloaded")
        }
    }
}

@Composable
private fun Status(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, color = color, style = MaterialTheme.typography.bodyMedium, maxLines = 1, modifier = modifier)
}

@Composable
private fun Action(icon: ImageVector, description: String, tag: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp).testTag(tag)) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(20.dp))
    }
}
