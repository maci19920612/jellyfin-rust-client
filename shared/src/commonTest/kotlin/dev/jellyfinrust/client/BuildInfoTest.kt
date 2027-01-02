package dev.jellyfinrust.client

import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.api.SystemInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BuildInfoTest {
    @Test
    fun formatCleanDirtyAndUnknown() {
        assertEquals("abc1234", BuildInfo("abc1234", dirty = false).commitLabel())
        assertEquals("abc1234-dirty", BuildInfo("abc1234", dirty = true).commitLabel())
        assertEquals("unknown", BuildInfo("unknown", dirty = false).commitLabel())
        assertEquals("unknown", BuildInfo("unknown", dirty = true).commitLabel())
        assertEquals("unknown", BuildInfo("  ", dirty = true).commitLabel())

        assertEquals("1.0.0 (abc1234)", BuildInfo("abc1234", dirty = false).format("1.0.0"))
        assertEquals("1.0.0 (abc1234-dirty)", BuildInfo("abc1234", dirty = true).format("1.0.0"))
        assertEquals("1.0.0 (unknown)", BuildInfo().format("1.0.0"))
    }

    @Test
    fun parseBuildInfoHandlesValidCommentsAndMissingValues() {
        assertEquals(BuildInfo("abc1234", dirty = false), parseBuildInfo("commit=abc1234\ndirty=false\n"))
        assertEquals(BuildInfo("deadbee", dirty = true), parseBuildInfo("# generated\n\ncommit = deadbee\ndirty = true\n"))
        assertEquals(BuildInfo("1234567", dirty = true), parseBuildInfo("commit=1234567\ndirty=1\n"))
        assertEquals(BuildInfo("1234567", dirty = false), parseBuildInfo("commit=1234567\n"))
        assertEquals(BuildInfo("unknown", dirty = true), parseBuildInfo("dirty=true\n"))
        assertEquals(BuildInfo(), parseBuildInfo(null))
        assertEquals(BuildInfo(), parseBuildInfo("   \n\t"))
        assertEquals(BuildInfo(), parseBuildInfo("not-a-property"))
    }

    @Test
    fun systemInfoDeserializesOptionalBuildFields() {
        val withBuild = ApiJson.decodeFromString(
            SystemInfo.serializer(),
            """{"Id":"s1","ServerName":"Home","Version":"12.4.0","BuildCommit":"def5678","BuildDirty":true}""",
        )
        assertEquals("12.4.0", withBuild.version)
        assertEquals("def5678", withBuild.buildCommit)
        assertTrue(withBuild.buildDirty)
        assertEquals("12.4.0 (def5678-dirty)", withBuild.formattedBuild())

        val withoutDirty = ApiJson.decodeFromString(
            SystemInfo.serializer(),
            """{"Version":"12.4.0","BuildCommit":"def5678"}""",
        )
        assertFalse(withoutDirty.buildDirty)
        assertEquals("12.4.0 (def5678)", withoutDirty.formattedBuild())

        val olderServer = ApiJson.decodeFromString(
            SystemInfo.serializer(),
            """{"Id":"s1","ServerName":"Legacy","Version":"10.11.0"}""",
        )
        assertNull(olderServer.buildCommit)
        assertFalse(olderServer.buildDirty)
        assertNull(olderServer.formattedBuild())

        assertNull(SystemInfo(version = "12.4.0", buildCommit = "  ").formattedBuild())
        assertEquals("def5678", SystemInfo(version = null, buildCommit = "def5678").formattedBuild())
    }

    @Test
    fun formatVersionReportIncludesServerOnlyWhenCommitPresent() {
        val clientOnly = formatVersionReport("1.0.0", BuildInfo("abc1234", dirty = false), serverInfo = null)
        assertEquals("Jellyfin Rust 1.0.0 (abc1234)", clientOnly)

        val olderServer = SystemInfo(version = "10.11.0")
        assertEquals(
            "Jellyfin Rust 1.0.0 (abc1234-dirty)",
            formatVersionReport("1.0.0", BuildInfo("abc1234", dirty = true), serverInfo = olderServer),
        )

        val withServerCommit = SystemInfo(version = "12.4.0", buildCommit = "def5678", buildDirty = false)
        assertEquals(
            "Jellyfin Rust 1.0.0 (abc1234)\nServer 12.4.0 (def5678)",
            formatVersionReport("1.0.0", BuildInfo("abc1234", dirty = false), serverInfo = withServerCommit),
        )
    }
}
