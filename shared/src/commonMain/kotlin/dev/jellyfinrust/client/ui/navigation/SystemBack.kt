package dev.jellyfinrust.client.ui.navigation

import androidx.compose.runtime.Composable

/** Handles the platform's own Back (Android's button and gesture) while [enabled]. */
@Composable
expect fun SystemBackHandler(enabled: Boolean, onBack: () -> Unit)
