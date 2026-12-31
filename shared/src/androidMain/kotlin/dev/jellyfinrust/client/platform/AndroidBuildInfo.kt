package dev.jellyfinrust.client.platform

import dev.jellyfinrust.client.BuildInfo
import dev.jellyfinrust.client.parseBuildInfo

internal fun loadAndroidBuildInfo(): BuildInfo = runCatching {
    BuildInfo::class.java.getResourceAsStream("/${BuildInfo.RESOURCE_NAME}")
        ?.bufferedReader(Charsets.UTF_8)
        ?.use { parseBuildInfo(it.readText()) }
}.getOrNull() ?: BuildInfo()
