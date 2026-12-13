package dev.jellyfinrust.client.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.jellyfinrust.client.AppInfo
import dev.jellyfinrust.client.ui.App

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = AppInfo.NAME,
        state = rememberWindowState(width = 1280.dp, height = 800.dp),
    ) {
        App()
    }
}
