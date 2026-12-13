package dev.jellyfinrust.client.storage

/** The desktop app's private data folder for [osName], following each OS's convention. */
fun desktopDataRoot(osName: String, env: Map<String, String>, userHome: String): String {
    val os = osName.lowercase()
    return when {
        "mac" in os || "darwin" in os -> "$userHome/Library/Application Support/JellyfinRust"
        "win" in os -> {
            val local = env["LOCALAPPDATA"]?.takeIf { it.isNotBlank() } ?: "$userHome\\AppData\\Local"
            "$local\\JellyfinRust"
        }
        else -> {
            val data = env["XDG_DATA_HOME"]?.takeIf { it.isNotBlank() } ?: "$userHome/.local/share"
            "$data/jellyfin-rust"
        }
    }
}
