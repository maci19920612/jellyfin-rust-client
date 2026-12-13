package dev.jellyfinrust.client.ui.navigation

import androidx.compose.runtime.Composable

/** iOS has no system Back button; the in-app back button covers it. */
@Composable
actual fun SystemBackHandler(enabled: Boolean, onBack: () -> Unit) = Unit
