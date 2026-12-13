package dev.jellyfinrust.client.storage

import kotlinx.io.files.Path

/** Bytes free for this app on the volume holding [path]. */
expect fun freeBytes(path: Path): Long
