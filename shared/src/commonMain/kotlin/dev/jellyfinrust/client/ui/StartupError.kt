package dev.jellyfinrust.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.ui.theme.JellyfinTheme

/** Shown instead of the app when its data folder or database can't be opened. */
@Composable
fun StartupErrorScreen(dataFolder: String?, reason: String) {
    JellyfinTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(contentAlignment = Alignment.Center) {
                Column(Modifier.widthIn(max = 560.dp).padding(32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${AppInfo.NAME} couldn't start", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        if (dataFolder != null) "It couldn't open its data folder or database:\n$dataFolder"
                        else "It couldn't find a place to keep its data.",
                    )
                    Text(reason, color = MaterialTheme.colorScheme.error)
                    Text(
                        "Check that the folder exists and that you can write to it, then start the app again.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
