package dev.jellyfinrust.client.ui.details

import dev.jellyfinrust.client.api.BaseItemDto
import kotlin.math.roundToLong

private const val TICKS_PER_SECOND = 10_000_000L

/** `1h 52m`, `45m`, rounded to the nearest minute and at least `1m`; null when unknown. */
fun formatRuntime(ticks: Long?): String? {
    if (ticks == null || ticks <= 0) return null
    val minutes = ((ticks + TICKS_PER_SECOND * 30) / (TICKS_PER_SECOND * 60)).coerceAtLeast(1)
    return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
}

/** `12:31` or `1:02:03`. */
fun formatPosition(ms: Long): String {
    val total = (ms.coerceAtLeast(0) / 1000)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    fun two(n: Long) = n.toString().padStart(2, '0')
    return if (h > 0) "$h:${two(m)}:${two(s)}" else "$m:${two(s)}"
}

/** `S1:E2 · Title`, or the title alone when the numbers are unknown. */
fun episodeLabel(item: BaseItemDto): String {
    val numbers = listOfNotNull(item.parentIndexNumber?.let { "S$it" }, item.indexNumber?.let { "E$it" }).joinToString(":")
    return if (numbers.isEmpty()) item.name else "$numbers · ${item.name}"
}

/** The line under a title: year, runtime, rating. */
fun metadataLine(item: BaseItemDto): String = listOfNotNull(
    item.productionYear?.toString(),
    formatRuntime(item.runTimeTicks),
    item.officialRating,
    item.communityRating?.let { "★ ${(it * 10).toInt() / 10.0}" },
).joinToString(" · ")

/** `19.7 MB`, in decimal units like the macOS Finder, with one decimal place. */
fun formatBytes(bytes: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.coerceAtLeast(0).toDouble()
    var unit = 0
    while (value >= 1000 && unit < units.lastIndex) {
        value /= 1000
        unit++
    }
    if (unit == 0) return "${bytes.coerceAtLeast(0)} B"
    var tenths = (value * 10).roundToLong()
    // 999.96 rounds to 1000.0, which is the next unit's 1.0.
    if (tenths >= 10_000 && unit < units.lastIndex) {
        unit++
        tenths = (value / 1000 * 10).roundToLong()
    }
    return "${tenths / 10}.${tenths % 10} ${units[unit]}"
}
