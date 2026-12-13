package dev.jellyfinrust.client.storage

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSNumber

@OptIn(ExperimentalForeignApi::class)
actual fun freeBytes(path: Path): Long {
    var dir: Path? = path
    val fm = NSFileManager.defaultManager
    while (dir != null && !fm.fileExistsAtPath(dir.toString())) dir = dir.parent
    val attrs = dir?.let { fm.attributesOfFileSystemForPath(it.toString(), null) } ?: return 0L
    return (attrs[NSFileSystemFreeSize] as? NSNumber)?.longLongValue ?: 0L
}
