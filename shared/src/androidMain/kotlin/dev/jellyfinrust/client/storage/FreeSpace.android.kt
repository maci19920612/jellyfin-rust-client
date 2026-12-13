package dev.jellyfinrust.client.storage

import android.os.StatFs
import kotlinx.io.files.Path
import java.io.File

actual fun freeBytes(path: Path): Long {
    var dir: File? = File(path.toString())
    while (dir != null && !dir.exists()) dir = dir.parentFile
    return dir?.let { StatFs(it.path).availableBytes } ?: 0L
}
