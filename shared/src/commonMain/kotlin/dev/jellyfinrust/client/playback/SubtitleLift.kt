package dev.jellyfinrust.client.playback

/**
 * How far subtitles must rise to clear controls [controlsHeight] px high at the bottom of the surface, as a part (0..1) of
 * the picture's height. The picture is centred in the surface with its own shape, so a black bar below it takes up some or all of
 * the controls. Until the picture's size is known it counts as filling the surface.
 */
fun subtitleLift(controlsHeight: Int, surfaceWidth: Int, surfaceHeight: Int, videoWidth: Int, videoHeight: Int): Float {
    if (controlsHeight <= 0 || surfaceWidth <= 0 || surfaceHeight <= 0) return 0f
    val full = surfaceHeight.toFloat()
    val picture = if (videoWidth <= 0 || videoHeight <= 0) full else minOf(full, surfaceWidth.toFloat() * videoHeight / videoWidth)
    val bar = (full - picture) / 2
    return ((controlsHeight - bar) / picture).coerceIn(0f, 1f)
}

enum class CueAnchor { Start, Middle, End }

/** Where a Media3 cue asks to be drawn, in Media3's terms; null is "unset". Positions and heights are parts (0..1) of the picture. */
data class CuePlace(
    val line: Float?,
    /** [line] counts text lines, from the top (0, 1, …) or from the bottom (-1, -2, …). */
    val lineIsNumber: Boolean = false,
    val lineAnchor: CueAnchor? = null,
    val position: Float? = null,
    /** It says how wide it is: WebVTT text always does, ASS and SRT text never. */
    val sized: Boolean = false,
    /** Written from top to bottom; Media3 draws it along the top or the bottom by rules of its own. */
    val vertical: Boolean = false,
    /** An image's height; null for text. */
    val imageHeight: Float? = null,
    val textLines: Int = 1,
)

/**
 * For the Android player, whose subtitle view can't raise only some of the cues: the new bottom edge of each of the [cues]
 * shown together, or null for one that stays where it is. Those at the bottom move up together, by what the lowest needs to clear [lift]
 * (see [subtitleLift]), so stacked ones stay stacked. Text that would leave the picture at the top is kept inside by Media3; an image is here.
 *
 * What has a place of its own stays, as in mpv: positioned ASS text (`\pos`), text at the top or in the middle, and
 * an image that starts in the upper half (a sign, or one image over the whole picture). [lineHeight] is that of the default text size.
 */
fun liftCues(cues: List<CuePlace>, lift: Float, lineHeight: Float): List<Float?> {
    val bottoms = cues.map { if (lift > 0f) it.restingBottom(lineHeight) else null }
    val shift = (bottoms.filterNotNull().maxOrNull() ?: 0f) - (1f - lift)
    if (shift <= 0f) return cues.map { null }
    return cues.mapIndexed { i, cue -> bottoms[i]?.let { (it - shift).coerceAtLeast(cue.imageHeight ?: -1f) } }
}

/** How many lines [text] takes where [charsPerLine] of its characters fit in one; a line that is too long goes on in the next. */
fun wrappedLines(text: String, charsPerLine: Int): Int = text.lines().sumOf { line ->
    if (charsPerLine <= 0) 1 else maxOf(1, (line.length + charsPerLine - 1) / charsPerLine)
}

/** The bottom edge of a cue that sits at the bottom because nothing else was asked for; null for any other. */
private fun CuePlace.restingBottom(lineHeight: Float): Float? = when {
    vertical -> null
    imageHeight != null -> {
        val top = when (lineAnchor) {
            CueAnchor.End -> (line ?: 1f) - imageHeight
            CueAnchor.Middle -> (line ?: 1f) - imageHeight / 2
            else -> line ?: 0f
        }
        if (top >= 0.5f) minOf(1f, top + imageHeight) else null
    }
    line == null -> 1f - VIEW_MARGIN
    lineIsNumber && line < 0 -> (1f + (line + 1) * lineHeight).takeIf { it >= 0.5f }
    lineIsNumber -> (line * lineHeight).let { top -> if (top >= 0.5f) minOf(1f, top + textLines * lineHeight) else null }
    // MP4's text (tx3g, the only one with a line and no horizontal position) and WebVTT's `line:90%`, which servers and
    // streaming services give to all their text: it is dialogue in the lower half, not a sign.
    position == null || sized -> {
        val below = when (lineAnchor) {
            CueAnchor.End -> 0f
            CueAnchor.Middle -> textLines * lineHeight / 2
            else -> textLines * lineHeight
        }
        if (line >= 0.5f) minOf(1f, line + below) else null
    }
    lineAnchor == CueAnchor.End && (isBottomSpot(ASS_MARGIN) || isBottomSpot(SRT_MARGIN)) -> line
    else -> null
}

/** Media3 puts ASS and tagged SRT text without a position of its own at fixed spots, [margin] from the edges or in the middle. */
private fun CuePlace.isBottomSpot(margin: Float): Boolean =
    near(line, 1 - margin) && (position == null || near(position, margin) || near(position, 0.5f) || near(position, 1 - margin))

private fun near(a: Float?, b: Float) = a != null && a > b - 0.0001f && a < b + 0.0001f

/** Media3's `SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION`, `SsaParser`'s and `SubripParser`'s margins. */
private const val VIEW_MARGIN = 0.08f
private const val ASS_MARGIN = 0.05f
private const val SRT_MARGIN = 0.08f
