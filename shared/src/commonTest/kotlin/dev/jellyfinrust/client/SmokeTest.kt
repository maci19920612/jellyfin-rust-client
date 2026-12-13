package dev.jellyfinrust.client

import kotlin.test.Test
import kotlin.test.assertEquals

class SmokeTest {
    @Test
    fun appNameIsJellyfinRust() {
        assertEquals("Jellyfin Rust", AppInfo.NAME)
    }
}
