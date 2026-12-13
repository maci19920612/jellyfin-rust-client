package dev.jellyfinrust.client.storage

import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopAppDirsTest {
    @Test
    fun macOs() = assertEquals(
        "/Users/a/Library/Application Support/JellyfinRust",
        desktopDataRoot("Mac OS X", emptyMap(), "/Users/a"),
    )

    @Test
    fun windowsUsesLocalAppData() = assertEquals(
        "C:\\Users\\a\\AppData\\Local\\JellyfinRust",
        desktopDataRoot("Windows 11", mapOf("LOCALAPPDATA" to "C:\\Users\\a\\AppData\\Local"), "C:\\Users\\a"),
    )

    @Test
    fun linuxUsesXdgDataHome() = assertEquals(
        "/x/data/jellyfin-rust",
        desktopDataRoot("Linux", mapOf("XDG_DATA_HOME" to "/x/data"), "/home/a"),
    )

    @Test
    fun linuxFallsBackToLocalShare() = assertEquals(
        "/home/a/.local/share/jellyfin-rust",
        desktopDataRoot("Linux", mapOf("XDG_DATA_HOME" to ""), "/home/a"),
    )
}
