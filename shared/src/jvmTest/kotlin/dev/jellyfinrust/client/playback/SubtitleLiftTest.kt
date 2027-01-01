package dev.jellyfinrust.client.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubtitleLiftTest {
    private val lineHeight = 0.07f

    /** Plain text, which Media3 puts 8 % above the bottom. */
    private val plain = CuePlace(line = null)

    /** ASS text as Media3 places it: at a spot for its alignment, or where `\pos` says. */
    private fun ass(line: Float, anchor: CueAnchor, position: Float = 0.5f) = CuePlace(line, lineAnchor = anchor, position = position)
    private fun image(top: Float, height: Float) = CuePlace(top, lineAnchor = CueAnchor.Start, position = 0.2f, imageHeight = height)

    private fun lifted(vararg cues: CuePlace, lift: Float = 0.3f) = liftCues(cues.toList(), lift, lineHeight)
    private fun assertNear(expected: Float, actual: Float?) = assertEquals(expected, actual ?: error("not moved"), 0.001f)

    @Test
    fun aPictureThatFillsTheHeightIsLiftedByTheControlsShareOfIt() {
        assertNear(0.25f, subtitleLift(controlsHeight = 270, surfaceWidth = 2400, surfaceHeight = 1080, videoWidth = 1280, videoHeight = 720))
        assertNear(1f, subtitleLift(controlsHeight = 2000, surfaceWidth = 1920, surfaceHeight = 1080, videoWidth = 1280, videoHeight = 720))
    }

    @Test
    fun theBlackBarBelowThePictureCounts() {
        // Portrait: the picture is far above the controls.
        assertEquals(0f, subtitleLift(controlsHeight = 500, surfaceWidth = 1080, surfaceHeight = 2400, videoWidth = 1280, videoHeight = 720))
        // A wide film on a 16:9 screen: 140 px of bar, so 160 of the 800 px of picture are covered.
        assertNear(0.2f, subtitleLift(controlsHeight = 300, surfaceWidth = 1920, surfaceHeight = 1080, videoWidth = 1920, videoHeight = 800))
        // Bars at the sides take up nothing.
        assertNear(0.25f, subtitleLift(controlsHeight = 270, surfaceWidth = 1920, surfaceHeight = 1080, videoWidth = 720, videoHeight = 1280))
    }

    @Test
    fun hiddenControlsLiftNothingAndAnUnknownPictureCountsAsFillingTheScreen() {
        assertEquals(0f, subtitleLift(0, 1920, 1080, 1920, 1080))
        assertEquals(0f, subtitleLift(100, 0, 0, 1920, 1080))
        assertNear(0.25f, subtitleLift(270, 1920, 1080, 0, 0))
    }

    @Test
    fun textAtTheBottomMovesOntoTheControls() {
        assertNear(0.7f, lifted(plain).single())
        assertNear(0.7f, lifted(ass(0.95f, CueAnchor.End)).single())
        assertNear(0.7f, lifted(ass(0.95f, CueAnchor.End, position = 0.05f)).single()) // aligned to the left corner
        assertNear(0.7f, lifted(ass(0.92f, CueAnchor.End)).single()) // {\an2} in an SRT file
        assertNear(0.7f, lifted(CuePlace(-1f, lineIsNumber = true, position = 0.5f)).single()) // WebVTT
    }

    @Test
    fun nothingMovesWithoutControlsOrWhenTheyAreBelowTheText() {
        assertNull(lifted(plain, lift = 0f).single())
        assertNull(lifted(plain, lift = 0.05f).single())
        assertNull(lifted(image(0.75f, 0.1f), lift = 0.1f).single())
    }

    @Test
    fun textWithAPlaceOfItsOwnStays() {
        val signs = listOf(
            ass(0.83f, CueAnchor.End, position = 0.195f), // \pos near the bottom
            ass(0.95f, CueAnchor.End, position = 0.3f), // \pos at the height of the usual spot
            ass(0.9f, CueAnchor.Start, position = 0.5f), // \an8\pos near the bottom
            ass(0.05f, CueAnchor.Start), // \an8
            ass(0.5f, CueAnchor.Middle), // \an5
            CuePlace(0f, lineIsNumber = true, position = 0.5f, sized = true), // WebVTT "line:0"
            CuePlace(0.1f, lineAnchor = CueAnchor.Start, position = 0.5f, sized = true), // WebVTT "line:10%"
            CuePlace(-14f, lineIsNumber = true, position = 0.5f, sized = true), // WebVTT "line:-14": counted from the bottom, but near the top
            CuePlace(-1f, lineIsNumber = true, sized = true, vertical = true),
        )
        assertEquals(signs.map { null }, liftCues(signs, 0.3f, lineHeight))
        // Also while a line of dialogue moves.
        assertEquals(List(signs.size) { null }, liftCues(signs + plain, 0.3f, lineHeight).dropLast(1))
        assertNear(0.7f, liftCues(signs + plain, 0.3f, lineHeight).last())
    }

    @Test
    fun stackedCuesStayStacked() {
        val (lower, upper) = lifted(CuePlace(-1f, lineIsNumber = true, position = 0.5f), CuePlace(-2f, lineIsNumber = true, position = 0.5f))
        assertNear(0.7f, lower)
        assertNear(0.7f - lineHeight, upper)
    }

    @Test
    fun mp4TextMovesByWhereItsLastLineEnds() {
        // Media3 gives the top of tx3g text, 85 % down, and no horizontal position.
        fun mp4(lines: Int) = CuePlace(0.85f, lineAnchor = CueAnchor.Start, textLines = lines)
        assertNear(0.7f, lifted(mp4(1)).single())
        assertNear(0.7f, lifted(mp4(2)).single())
        assertNull(lifted(mp4(1), lift = 0.05f).single())
        assertNear(0.95f, lifted(mp4(2), lift = 0.05f).single())
        assertNull(lifted(CuePlace(0.1f, lineAnchor = CueAnchor.Start)).single())
    }

    @Test
    fun aLineTooLongForThePictureCountsAsTheLinesItTakes() {
        assertEquals(1, wrappedLines("", 40))
        assertEquals(1, wrappedLines("x".repeat(40), 40))
        assertEquals(2, wrappedLines("x".repeat(41), 40))
        assertEquals(4, wrappedLines("x".repeat(90) + "\nshort", 40))
        assertEquals(2, wrappedLines("one\ntwo", 0)) // the view has no size yet
        // MP4 text that wraps ends lower, so controls that cover little already raise it.
        assertNear(0.95f, lifted(CuePlace(0.85f, lineAnchor = CueAnchor.Start, textLines = wrappedLines("x".repeat(50), 40)), lift = 0.05f).single())
    }

    @Test
    fun webVttTextWithALineInTheLowerHalfMovesToo() {
        fun vtt(line: Float, anchor: CueAnchor, lines: Int = 1) = CuePlace(line, lineAnchor = anchor, position = 0.5f, sized = true, textLines = lines)
        assertNear(0.7f, lifted(vtt(0.9f, CueAnchor.Start, lines = 2)).single()) // "line:90%"
        assertNear(0.7f, lifted(vtt(0.9f, CueAnchor.End)).single()) // "line:90%,end"
        assertNear(0.7f, lifted(vtt(0.84f, CueAnchor.Middle)).single())
        fun numbered(line: Float) = CuePlace(line, lineIsNumber = true, position = 0.5f, sized = true)
        assertNear(0.7f, lifted(numbered(13f)).single()) // "line:13", as counted from the top
        assertNull(lifted(numbered(3f)).single())
        assertNull(lifted(vtt(0.6f, CueAnchor.Start), lift = 0.3f).single(), "it ends above the controls")
    }

    @Test
    fun imagesInTheLowerHalfMoveTogetherAndOthersStay() {
        val (sign, first, second) = lifted(image(0.05f, 0.1f), image(0.75f, 0.08f), image(0.85f, 0.08f))
        assertNull(sign)
        assertNear(0.7f, second)
        assertNear(0.6f, first)
        assertNull(lifted(image(0f, 1f)).single(), "an image over the whole picture has nowhere to go")
    }

    @Test
    fun anImageNeverLeavesThePictureAtTheTop() {
        assertNear(0.2f, lifted(image(0.75f, 0.2f), lift = 0.95f).single())
        assertTrue(lifted(plain, lift = 1f).single()!! <= 0f) // text: Media3 keeps it inside
    }

    private fun assertMoves(expected: List<Float>, vararg cues: CuePlace) =
        stackCues(cues.toList(), lineHeight).forEachIndexed { i, move -> assertEquals(expected[i], move, 0.001f, "cue $i") }

    @Test
    fun assLinesAtTheSameSpotStackFromTheEdge() {
        val bottom = ass(0.95f, CueAnchor.End)
        val top = ass(0.05f, CueAnchor.Start)
        assertMoves(listOf(0f, 0f, -2 * lineHeight, lineHeight), bottom.copy(textLines = 2), top, bottom, top)
        // By their own text size, where they have one.
        assertMoves(listOf(0f, -0.1f), bottom.copy(ownLineHeight = 0.1f), bottom)
    }

    @Test
    fun cuesAtDifferentSpotsOrLayersAndOtherFormatsDoNotStack() {
        val apart = listOf(
            ass(0.95f, CueAnchor.End),
            ass(0.95f, CueAnchor.End).copy(layer = 1), // the same text again, for its outline
            ass(0.95f, CueAnchor.End, position = 0.05f),
            ass(0.3f, CueAnchor.End), ass(0.3f, CueAnchor.End), // \pos
            plain, plain, // SRT
            ass(0.92f, CueAnchor.End), ass(0.92f, CueAnchor.End), // {\an2} in an SRT file
            CuePlace(0.95f, lineAnchor = CueAnchor.End, position = 0.5f, sized = true), CuePlace(-1f, lineIsNumber = true, position = 0.5f), // WebVTT
            image(0.05f, 0.1f), image(0.05f, 0.1f),
        )
        assertMoves(apart.map { 0f }, *apart.toTypedArray())
    }
}
