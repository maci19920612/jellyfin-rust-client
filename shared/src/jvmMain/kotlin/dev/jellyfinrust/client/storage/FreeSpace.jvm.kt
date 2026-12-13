package dev.jellyfinrust.client.storage

import kotlinx.io.files.Path
import java.io.File

actual fun freeBytes(path: Path): Long {
    var dir: File? = File(path.toString())
    while (dir != null && !dir.exists()) dir = dir.parentFile
    return dir?.usableSpace ?: 0L
}
