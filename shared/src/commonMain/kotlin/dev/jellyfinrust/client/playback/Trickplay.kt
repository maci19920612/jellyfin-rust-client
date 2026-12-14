package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.TrickplayInfoDto
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart
import kotlin.math.roundToInt

/**
 * An item's trickplay: sheets of video frames the seek bar shows while seeking, as the web player
 * does. [sheets] are the widths the server made, narrowest first.
 */
data class Trickplay(val serverUrl: String, val itemId: String, val mediaSourceId: String, val sheets: List<TrickplayInfoDto>) {
    /** The URL of sheet [index] of one width, versioned so sheets made again get another URL. */
    fun sheetUrl(info: TrickplayInfoDto, index: Int): String =
        "$serverUrl/Videos/${itemId.encodeURLPathPart()}/Trickplay/${info.width}/$index.jpg" +
            "?MediaSourceId=${mediaSourceId.encodeURLParameter()}&v=${info.version}"
}

/** Where a frame is: [sheet], and [column] and [row] in it. */
data class TrickplayTile(val sheet: Int, val column: Int, val row: Int)

private val TrickplayInfoDto.version get() = "$interval-${tileWidth}x$tileHeight-$thumbnailCount-$bandwidth"

private val TrickplayInfoDto.usable get() = thumbnailCount > 0 && interval > 0 && tileWidth > 0 && tileHeight > 0 && width > 0 && height > 0

/**
 * The sheets of the media source being played, [playedSourceId], if it has usable ones; never
 * another version's. When the played source is unknown, the item's own.
 */
fun trickplayOf(item: BaseItemDto, serverUrl: String, playedSourceId: String? = null): Trickplay? {
    val manifest = item.trickplay ?: return null
    val source = playedSourceId ?: item.id
    val sheets = manifest[source].orEmpty().values.filter { it.usable }.sortedBy { it.width }
    if (sheets.isEmpty()) return null
    return Trickplay(serverUrl, item.id, source, sheets)
}

/** As jellyfin-web picks it: the widest no wider than [maxPx] (20 % of the screen's width), or the narrowest when all are wider. */
fun pickTrickplayWidth(infos: List<TrickplayInfoDto>, maxPx: Double): TrickplayInfoDto? =
    infos.filter { it.width <= maxPx }.maxByOrNull { it.width } ?: infos.minByOrNull { it.width }

/** The tile of the frame at [positionMs]: one frame per interval, the last one for later positions. */
fun TrickplayInfoDto.tileAt(positionMs: Long): TrickplayTile {
    val frame = (positionMs.coerceAtLeast(0) / interval.coerceAtLeast(1)).coerceAtMost((thumbnailCount - 1).coerceAtLeast(0).toLong()).toInt()
    val perSheet = (tileWidth * tileHeight).coerceAtLeast(1)
    val inSheet = frame % perSheet
    return TrickplayTile(frame / perSheet, inSheet % tileWidth.coerceAtLeast(1), inSheet / tileWidth.coerceAtLeast(1))
}

/** How the frame's sheet is drawn so that one tile fills the frame: the sheet's size, and where its top left goes (negative). */
data class TileDraw(val sheetWidth: Float, val sheetHeight: Float, val offsetX: Float, val offsetY: Float)

/** [tile] of a grid of frames shown [frameWidth] x [frameHeight] big. */
fun tileDraw(info: TrickplayInfoDto, tile: TrickplayTile, frameWidth: Float, frameHeight: Float) = TileDraw(
    frameWidth * info.tileWidth, frameHeight * info.tileHeight, -tile.column * frameWidth, -tile.row * frameHeight,
)

/**
 * The pixels to decode a sheet at when its frames are shown [frameDp] wide on a screen of [density]:
 * what is shown, but never more than the sheet has.
 */
fun sheetRequestSize(info: TrickplayInfoDto, frameDp: Float, density: Float): Pair<Int, Int> {
    val scale = minOf(frameDp * density / info.width, 1f)
    return (info.width * info.tileWidth * scale).roundToInt() to (info.height * info.tileHeight * scale).roundToInt()
}

/** The sheets to load ahead while playing at [positionMs], as the web does: the position's own and the next, if there is one. */
fun TrickplayInfoDto.sheetsToPreload(positionMs: Long): List<Int> {
    val current = tileAt(positionMs).sheet
    val perSheet = (tileWidth * tileHeight).coerceAtLeast(1)
    val last = (thumbnailCount - 1).coerceAtLeast(0) / perSheet
    return (current..minOf(current + 1, last)).toList()
}
