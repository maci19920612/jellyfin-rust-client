package dev.jellyfinrust.client.ui.navigation

import androidx.compose.runtime.Composable

/** Desktop has no system Back; the in-app back button covers it. */
@Composable
actual fun SystemBackHandler(enabled: Boolean, onBack: () -> Unit) = Unit
