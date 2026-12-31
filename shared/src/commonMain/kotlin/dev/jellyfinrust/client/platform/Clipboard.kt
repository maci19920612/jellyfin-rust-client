package dev.jellyfinrust.client.platform

import androidx.compose.ui.platform.ClipEntry

/** Wraps plain [text] as a platform [ClipEntry] for Compose's `LocalClipboard`. */
expect fun plainTextClipEntry(text: String): ClipEntry
