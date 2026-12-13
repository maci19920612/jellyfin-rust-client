package dev.jellyfinrust.client

import androidx.compose.ui.window.ComposeUIViewController
import dev.jellyfinrust.client.ui.App
import platform.UIKit.UIViewController

@Suppress("FunctionName", "unused") // Called from Swift.
fun MainViewController(): UIViewController = ComposeUIViewController { App() }
