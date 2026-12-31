package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.BaseItemDto

/**
 * The lines of the player's title bar for [item]: an episode's series, then its numbers and name
 * (`S1:E2 - Name`); anything else has its name alone. What isn't known is left out with its
 * separator, and an episode with only one line to show has it as the first.
 */
fun playerTitles(item: BaseItemDto): Pair<String, String?> {
    if (item.type != "Episode") return item.name to null
    val episode = listOf(numbers(item), item.name).filter { it.isNotBlank() }.joinToString(" - ")
    val series = item.seriesName.orEmpty()
    return if (series.isBlank()) episode to null else series to episode.ifEmpty { null }
}

/** [playerTitles] in one short line: an episode as its series and numbers (`Series S1:E2`), or its name where there are none. */
fun shortTitle(item: BaseItemDto): String {
    val (title, episode) = playerTitles(item)
    return if (episode == null) title else "$title ${numbers(item).ifEmpty { episode }}"
}

private fun numbers(item: BaseItemDto) = listOfNotNull(item.parentIndexNumber?.let { "S$it" }, item.indexNumber?.let { "E$it" }).joinToString(":")
