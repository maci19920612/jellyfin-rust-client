package dev.jellyfinrust.client

import dev.jellyfinrust.client.api.SystemInfo

/** Commit metadata captured at build time, separate from [AppInfo.VERSION] (which is sent to the server). */
data class BuildInfo(
    val commit: String = UNKNOWN_COMMIT,
    val dirty: Boolean = false,
) {
    /** The commit label shown to users: `abc1234`, `abc1234-dirty`, or `unknown`. */
    fun commitLabel(): String {
        val hash = commit.trim().ifEmpty { UNKNOWN_COMMIT }
        return if (dirty && hash != UNKNOWN_COMMIT) "$hash-dirty" else hash
    }

    /** Version and commit together, e.g. `1.0.0 (abc1234)`, `1.0.0 (abc1234-dirty)`, or `1.0.0 (unknown)`. */
    fun format(version: String = AppInfo.VERSION): String = "$version (${commitLabel()})"

    companion object {
        const val UNKNOWN_COMMIT = "unknown"
        const val RESOURCE_NAME = "build-info.properties"
    }
}

/** Parses `commit=...` and `dirty=...` lines from [BuildInfo.RESOURCE_NAME]. Missing or blank values yield defaults. */
fun parseBuildInfo(text: String?): BuildInfo {
    if (text.isNullOrBlank()) return BuildInfo()
    var commit = BuildInfo.UNKNOWN_COMMIT
    var dirty = false
    for (rawLine in text.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith('#')) continue
        val eq = line.indexOf('=')
        if (eq <= 0) continue
        val key = line.substring(0, eq).trim()
        val value = line.substring(eq + 1).trim()
        when (key) {
            "commit" -> if (value.isNotEmpty()) commit = value
            "dirty" -> dirty = value.equals("true", ignoreCase = true) || value == "1"
        }
    }
    return BuildInfo(commit = commit, dirty = dirty)
}

/** Text copied to the clipboard for a bug report: app version + commit, plus server version + commit when known. */
fun formatVersionReport(
    version: String = AppInfo.VERSION,
    buildInfo: BuildInfo,
    serverInfo: SystemInfo? = null,
): String = buildString {
    append(AppInfo.NAME).append(' ').append(buildInfo.format(version))
    serverInfo?.formattedBuild()?.let { serverBuild ->
        append('\n').append("Server ").append(serverBuild)
    }
}
