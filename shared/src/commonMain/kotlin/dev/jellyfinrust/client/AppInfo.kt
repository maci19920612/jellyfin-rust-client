package dev.jellyfinrust.client

/** Fixed facts about the app that every platform shares. */
object AppInfo {
    const val NAME = "Jellyfin Rust"
    /** From `app.version` in gradle.properties; sent to the server without any commit hash. */
    const val VERSION = APP_VERSION
}
