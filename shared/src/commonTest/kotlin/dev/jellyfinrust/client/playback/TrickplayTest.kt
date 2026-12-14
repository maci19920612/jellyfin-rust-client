package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.TrickplayInfoDto
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TrickplayTest {
    private fun info(width: Int, count: Int = 132) =
        TrickplayInfoDto(width = width, height = width * 9 / 16, tileWidth = 10, tileHeight = 10, thumbnailCount = count, interval = 10_000, bandwidth = 1)

    @Test
    fun parsesTheItemsTrickplayManifest() {
        val json = """{"Id":"it","Name":"Ep","Trickplay":{"it":{"320":{"Width":320,"Height":180,"TileWidth":10,"TileHeight":10,"ThumbnailCount":6,"Interval":10000,"Bandwidth":593}}}}"""
        val item = Json { ignoreUnknownKeys = true }.decodeFromString(BaseItemDto.serializer(), json)
        assertEquals(info(320, 6).copy(bandwidth = 593), item.trickplay!!["it"]!!["320"])
        assertNull(Json.decodeFromString(BaseItemDto.serializer(), """{"Id":"it"}""").trickplay)
    }

    @Test
    fun picksTheWidestThatFitsOrTheNarrowest() {
        val infos = listOf(info(480), info(320), info(640))
        assertEquals(480, pickTrickplayWidth(infos, 500.0)?.width)
        assertEquals(640, pickTrickplayWidth(infos, 1000.0)?.width)
        assertEquals(320, pickTrickplayWidth(infos, 100.0)?.width)
        assertNull(pickTrickplayWidth(emptyList(), 100.0))
    }

    @Test
    fun positionsMapToSheetsAndTiles() {
        val i = info(320, 132)
        assertEquals(TrickplayTile(0, 0, 0), i.tileAt(0))
        assertEquals(TrickplayTile(0, 0, 0), i.tileAt(9_999))
        assertEquals(TrickplayTile(0, 1, 0), i.tileAt(10_000))
        assertEquals(TrickplayTile(0, 2, 1), i.tileAt(125_000))
        assertEquals(TrickplayTile(1, 0, 0), i.tileAt(1_000_000))
        // Past the last frame: the last frame. Before the start: the first.
        assertEquals(TrickplayTile(1, 1, 3), i.tileAt(5_000_000))
        assertEquals(TrickplayTile(0, 0, 0), i.tileAt(-3_000))
    }

    @Test
    fun theSheetUrlNamesTheItemWidthSheetAndVersion() {
        val tp = Trickplay("http://host/jf", "it", "src", listOf(info(320, 132)))
        assertEquals("http://host/jf/Videos/it/Trickplay/320/1.jpg?MediaSourceId=src&v=10000-10x10-132-1", tp.sheetUrl(tp.sheets[0], 1))
    }

    @Test
    fun itemsWithoutUsableSheetsGetNoPreview() {
        fun item(manifest: Map<String, Map<String, TrickplayInfoDto>>?) = BaseItemDto(id = "it", trickplay = manifest)
        assertNull(trickplayOf(item(null), "http://h"))
        assertNull(trickplayOf(item(emptyMap()), "http://h"))
        assertNull(trickplayOf(item(mapOf("it" to emptyMap())), "http://h"))
        assertNull(trickplayOf(item(mapOf("it" to mapOf("320" to info(320, 0)))), "http://h"))
        val tp = trickplayOf(item(mapOf("it" to mapOf("320" to info(320), "160" to info(160)))), "http://h")!!
        assertEquals("it", tp.mediaSourceId)
        assertEquals(listOf(160, 320), tp.sheets.map { it.width })
    }

    @Test
    fun thePlayedSourcesSheetsAreUsedNotAnotherVersions() {
        val manifest = mapOf("it" to mapOf("320" to info(320)), "v2" to mapOf("160" to info(160)))
        val item = BaseItemDto(id = "it", trickplay = manifest)
        assertEquals(listOf(160), trickplayOf(item, "http://h", "v2")!!.sheets.map { it.width })
        assertEquals("v2", trickplayOf(item, "http://h", "v2")!!.mediaSourceId)
        // A played source without sheets: none, not the other version's.
        assertNull(trickplayOf(item, "http://h", "v3"))
        // The played source isn't known: the item's own.
        assertEquals("it", trickplayOf(item, "http://h", null)!!.mediaSourceId)
        assertNull(trickplayOf(BaseItemDto(id = "x", trickplay = manifest), "http://h", null))
    }

    @Test
    fun thePlayingPositionsSheetAndTheNextAreLoadedAhead() {
        val i = info(320, 132) // 100 frames a sheet: two sheets
        assertEquals(listOf(0, 1), i.sheetsToPreload(0))
        assertEquals(listOf(0, 1), i.sheetsToPreload(999_000))
        // The last sheet has no next.
        assertEquals(listOf(1), i.sheetsToPreload(1_000_000))
        assertEquals(listOf(1), i.sheetsToPreload(9_000_000))
        assertEquals(listOf(0), info(320, 6).sheetsToPreload(30_000))
    }
}
