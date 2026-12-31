package dev.jellyfinrust.client.platform

import dev.jellyfinrust.client.BuildInfo
import dev.jellyfinrust.client.parseBuildInfo
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSBundle
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile

@OptIn(ExperimentalForeignApi::class)
internal fun loadIosBuildInfo(): BuildInfo {
    val path = NSBundle.mainBundle.pathForResource("build-info", ofType = "properties") ?: return BuildInfo()
    val text = NSString.stringWithContentsOfFile(path, encoding = NSUTF8StringEncoding, error = null) ?: return BuildInfo()
    return parseBuildInfo(text)
}
