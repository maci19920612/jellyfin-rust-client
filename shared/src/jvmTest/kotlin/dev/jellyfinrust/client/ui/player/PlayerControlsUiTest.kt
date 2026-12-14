package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.Track
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import androidx.compose.ui.test.getUnclippedBoundsInRoot

@OptIn(ExperimentalTestApi::class)
class PlayerControlsUiTest {
    private val ui = PlayerUi(
        title = "Test Movie",
        player = PlayerState(
            status = PlayerStatus.Playing, positionMs = 30_000, durationMs = 60_000, volume = 80,
            audioTracks = listOf(
                Track(1, null, "eng", "aac", selected = true, external = false),
                Track(2, "Commentary", "eng", "aac", selected = false, external = false),
            ),
            subtitleTracks = listOf(
                Track(1, "English (embedded)", "eng", "subrip", selected = false, external = false),
                Track(2, "ENG (srt)", "eng", "subrip", selected = true, external = true),
            ),
        ),
    )
    private val actions = mutableListOf<PlayerAction>()
    private val audio = mutableListOf<Int>()
    private val subtitles = mutableListOf<Int?>()
    private val volumes = mutableListOf<Int>()
    private val menus = mutableListOf<Boolean>()
    private val sleeps = mutableListOf<Int?>()

    private fun androidx.compose.ui.test.ComposeUiTest.show(state: PlayerUi = ui) = setContent {
        JellyfinTheme {
            PlayerControls(
                state,
                onAction = { actions += it },
                onSeekTo = {},
                onSelectAudio = { audio += it },
                onSelectSubtitle = { subtitles += it },
                onVolume = { volumes += it },
                onMenuOpenChanged = { menus += it },
                onSleepTimer = { sleeps += it },
                now = { 1_000_000L },
            )
        }
    }

    private val episodeUi = ui.copy(
        isEpisode = true,
        previous = EpisodeLink("e1", "S1:E1 · Pilot"),
        next = EpisodeLink("e3", "S2:E1 · Return"),
    )

    @Test
    fun anEpisodeShowsPreviousAndNextAndTheirClicksCallThrough() = runComposeUiTest {
        show(episodeUi)
        onNodeWithTag("player.previous").assertIsDisplayed().assertIsEnabled()
        onNodeWithTag("player.next").assertIsDisplayed().assertIsEnabled()
        onNodeWithContentDescription("Next episode: S2:E1 · Return").assertIsDisplayed()
        onNodeWithTag("player.previous").performClick()
        onNodeWithTag("player.next").performClick()
        assertEquals(listOf(PlayerAction.PreviousEpisode, PlayerAction.NextEpisode), actions)
    }

    @Test
    fun theFirstEpisodeHasADisabledPreviousButton() = runComposeUiTest {
        show(episodeUi.copy(previous = null))
        onNodeWithTag("player.previous").assertIsDisplayed().assertIsNotEnabled()
        onNodeWithTag("player.next").assertIsEnabled()
        onNodeWithTag("player.previous").performClick()
        assertEquals(emptyList(), actions)
    }

    @Test
    fun theLastEpisodeHasADisabledNextButton() = runComposeUiTest {
        show(episodeUi.copy(next = null))
        onNodeWithTag("player.next").assertIsDisplayed().assertIsNotEnabled()
        onNodeWithContentDescription("No next episode").assertIsDisplayed()
        onNodeWithTag("player.previous").assertIsEnabled()
    }

    @Test
    fun aMovieHasRestartInPlaceOfPreviousAndNoNextButton() = runComposeUiTest {
        val seeks = mutableListOf<Long>()
        setContent { JellyfinTheme { PlayerControls(ui, onAction = { actions += it }, onSeekTo = { seeks += it }, onSelectAudio = {}, onSelectSubtitle = {}, onVolume = {}) } }
        onNodeWithTag("player.previous").assertDoesNotExist()
        onNodeWithTag("player.next").assertDoesNotExist()
        onNodeWithContentDescription("Restart").assertIsDisplayed()
        onNodeWithTag("player.restart").performClick()
        assertEquals(listOf(0L), seeks)
        assertEquals(emptyList(), actions)
    }

    @Test
    fun anEpisodeHasNoRestartButton() = runComposeUiTest {
        show(episodeUi)
        onNodeWithTag("player.restart").assertDoesNotExist()
    }

    private fun androidx.compose.ui.test.ComposeUiTest.showNarrow(state: PlayerUi, width: Int) = setContent {
        JellyfinTheme {
            androidx.compose.foundation.layout.Box(Modifier.width(width.dp)) {
                PlayerControls(state, onAction = {}, onSeekTo = {}, onSelectAudio = {}, onSelectSubtitle = {}, onVolume = {})
            }
        }
    }

    @Test
    fun fullscreenFitsAtTheTabletsPortraitWidthForAnEpisodeAndAMovie() = runComposeUiTest {
        for (state in listOf(episodeUi, ui)) {
            for (width in listOf(600, 601, 640)) {
                showNarrow(state, width)
                onNodeWithTag("player.fullscreen").assertIsDisplayed().assertWidthIsEqualTo(40.dp)
            }
        }
    }

    @Test
    fun onPhonesFullscreenAndMuteStayOnScreenInASecondRow() = runComposeUiTest {
        for (state in listOf(episodeUi, ui)) {
            for (width in listOf(360, 411, 640)) {
                showNarrow(state, width)
                for (tag in listOf("player.fullscreen", "player.mute", "player.subtitleMenu", "player.audioMenu")) {
                    onNodeWithTag(tag).assertIsDisplayed().assertWidthIsEqualTo(40.dp)
                }
                // The web's phone layout: the main buttons centred on the first row, the side ones across a second.
                val play = onNodeWithTag("player.playPause").getUnclippedBoundsInRoot()
                val fullscreen = onNodeWithTag("player.fullscreen").getUnclippedBoundsInRoot()
                assertTrue(fullscreen.top >= play.bottom, "fullscreen is on its own row at $width dp")
                assertTrue(fullscreen.right <= width.dp)
                val first = onNodeWithTag(if (state.isEpisode) "player.previous" else "player.restart").getUnclippedBoundsInRoot()
                val last = onNodeWithTag(if (state.isEpisode) "player.next" else "player.fastForward").getUnclippedBoundsInRoot()
                assertTrue(kotlin.math.abs((first.left.value + last.right.value) / 2 - width / 2f) < 2f, "primary buttons centred at $width dp")
            }
        }
    }

    @Test
    fun theVolumeSliderAndEndTimeGiveWayOnNarrowBarsAsOnTheWeb() = runComposeUiTest {
        showNarrow(ui, 800)
        onNodeWithTag("player.endsAt").assertDoesNotExist() // web: hidden up to 820 px
        onNodeWithTag("player.volume").assertIsDisplayed() // web: a short one up to 820, none up to 720
    }

    @Test
    fun wideBarsKeepTheEndTimeAndVolume() = runComposeUiTest {
        showNarrow(ui, 1000)
        onNodeWithTag("player.endsAt").assertIsDisplayed()
        onNodeWithTag("player.volume").assertIsDisplayed()
    }

    @Test
    fun narrowestBarsDropTheVolumeSlider() = runComposeUiTest {
        showNarrow(ui, 720)
        onNodeWithTag("player.volume").assertDoesNotExist()
        onNodeWithTag("player.mute").assertIsDisplayed()
    }

    @Test
    fun subtitleMenuListsTracksAndOff() = runComposeUiTest {
        show()
        onNodeWithTag("player.subtitleMenu").performClick()
        onNodeWithText("Off").assertIsDisplayed()
        onNodeWithText("English (embedded)").assertIsDisplayed()
        onNodeWithTag("player.subtitle.2").assertIsDisplayed()
        onNodeWithText("English (embedded)").performClick()
        onNodeWithTag("player.subtitleMenu").performClick()
        onNodeWithTag("player.subtitle.off").performClick()
        assertEquals(listOf(1, null), subtitles)
    }

    @Test
    fun theCheckedTrackKeepsItsLabelForAccessibility() = runComposeUiTest {
        show()
        onNodeWithTag("player.subtitleMenu").performClick()
        // Each item is one node read as its label, with the check as a state, not as a name.
        onNodeWithTag("player.subtitle.2").assertTrackItem("ENG (srt)", selected = true)
        onNodeWithTag("player.subtitle.1").assertTrackItem("English (embedded)", selected = false)
        onNodeWithTag("player.subtitle.off").assertTrackItem("Off", selected = false)
        onNodeWithTag("player.subtitle.2").performClick()
        onNodeWithTag("player.audioMenu").performClick()
        onNodeWithTag("player.audio.1").assertTrackItem("eng", selected = true)
        onNodeWithTag("player.audio.2").assertTrackItem("Commentary", selected = false)
    }

    /** The server's streams of a multi-track file, with the player's tracks as mpv or Media3 number them. */
    private val multiTrack = listOf(
        dev.jellyfinrust.client.api.MediaStream(1, "Audio", "ac3", "eng", "Surround", channels = 6),
        dev.jellyfinrust.client.api.MediaStream(2, "Audio", "aac", "hun", channels = 2, isDefault = true),
        dev.jellyfinrust.client.api.MediaStream(3, "Subtitle", "subrip", "eng", "English"),
        dev.jellyfinrust.client.api.MediaStream(4, "Subtitle", "subrip", "hun", "Forced", isForced = true),
        dev.jellyfinrust.client.api.MediaStream(5, "Subtitle", "srt", "hun", "HUN (srt)", isExternal = true),
    )
    private val multiUi = ui.copy(
        streams = multiTrack,
        player = ui.player.copy(
            audioTracks = listOf(
                Track(1, null, null, null, selected = false, external = false),
                Track(2, null, null, null, selected = true, external = false),
            ),
            subtitleTracks = listOf(
                Track(1, null, null, null, selected = false, external = false),
                Track(2, null, null, null, selected = false, external = false),
                Track(3, "HUN (srt)", "hun", null, selected = false, external = true),
            ),
        ),
    )

    @Test
    fun theButtonsAreNamedAsInTheWeb() = runComposeUiTest {
        show()
        onNodeWithContentDescription("Subtitles").assertIsDisplayed()
        onNodeWithContentDescription("Audio Track").assertIsDisplayed()
    }

    @Test
    fun theMenusShowTheServersLabelsInItsOrder() = runComposeUiTest {
        show(multiUi)
        onNodeWithTag("player.subtitleMenu").performClick()
        onNodeWithTag("player.subtitle.off").assertTrackItem("Off", selected = true)
        onNodeWithTag("player.subtitle.1").assertTrackItem("English - SUBRIP", selected = false)
        onNodeWithTag("player.subtitle.2").assertTrackItem("Forced - Hungarian - SUBRIP", selected = false)
        onNodeWithTag("player.subtitle.3").assertTrackItem("Hungarian - HUN (srt) - SUBRIP", selected = false)
        onNodeWithTag("player.subtitle.1").performClick()
        onNodeWithTag("player.audioMenu").performClick()
        onNodeWithTag("player.audio.1").assertTrackItem("English - Surround - Dolby Digital - 5.1", selected = false)
        onNodeWithTag("player.audio.2").assertTrackItem("Hungarian - AAC - Stereo - Default", selected = true)
        onNodeWithTag("player.audio.1").performClick()
        assertEquals(listOf<Int?>(1), subtitles)
        assertEquals(listOf(1), audio)
    }

    @Test
    fun aTranscodesAudioMenuListsEveryStreamOfTheFileAndPicksByStreamIndex() = runComposeUiTest {
        // The player has one audio track of a transcode; the menu is the file's streams, and a choice asks the server for another.
        val transcode = multiUi.copy(
            player = multiUi.player.copy(audioTracks = listOf(Track(1, null, "hun", "aac", selected = true, external = false))),
            audioChoices = listOf(
                dev.jellyfinrust.client.playback.MenuTrack(1, "English - Dolby Digital - 5.1", selected = false, streamIndex = 1),
                dev.jellyfinrust.client.playback.MenuTrack(2, "Hungarian - AAC - Stereo - Default", selected = true, streamIndex = 2),
            ),
        )
        show(transcode)
        onNodeWithTag("player.audioMenu").performClick()
        onNodeWithTag("player.audio.1").assertTrackItem("English - Dolby Digital - 5.1", selected = false)
        onNodeWithTag("player.audio.2").assertTrackItem("Hungarian - AAC - Stereo - Default", selected = true)
        onNodeWithTag("player.audio.1").performClick()
        assertEquals(listOf(1), audio)
    }

    @Test
    fun aTranscodesUnloadedSubtitlesAreListedAfterTheLoadedOnesAndPickedByTheirOwnId() = runComposeUiTest {
        val transcode = multiUi.copy(
            unloadedSubtitles = listOf(dev.jellyfinrust.client.playback.MenuTrack(-4, "Hungarian - SUBRIP", selected = false, streamIndex = 3)),
        )
        show(transcode)
        onNodeWithTag("player.subtitleMenu").performClick()
        onNodeWithTag("player.subtitle.-4").assertTrackItem("Hungarian - SUBRIP", selected = false)
        onNodeWithTag("player.subtitle.-4").performClick()
        assertEquals(listOf<Int?>(-4), subtitles)
    }

    @Test
    fun offIsNotCheckedWhileATrackIs() = runComposeUiTest {
        show(multiUi.copy(player = multiUi.player.copy(subtitleTracks = multiUi.player.subtitleTracks.map { it.copy(selected = it.id == 3) })))
        onNodeWithTag("player.subtitleMenu").performClick()
        onNodeWithTag("player.subtitle.off").assertTrackItem("Off", selected = false)
        onNodeWithTag("player.subtitle.3").assertTrackItem("Hungarian - HUN (srt) - SUBRIP", selected = true)
    }

    private fun SemanticsNodeInteraction.assertTrackItem(label: String, selected: Boolean) {
        assert(SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(label))))
        assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        if (selected) assertIsSelected() else assertIsNotSelected()
    }

    @Test
    fun menusReportWhenTheyOpenAndClose() = runComposeUiTest {
        show()
        onNodeWithTag("player.subtitleMenu").performClick()
        onNodeWithTag("player.subtitle.off").performClick()
        onNodeWithTag("player.audioMenu").performClick()
        onNodeWithText("Commentary").performClick()
        waitForIdle()
        assertEquals(listOf(true, false, true, false), menus)
    }

    @Test
    fun selectingAudioCallsBack() = runComposeUiTest {
        show()
        onNodeWithTag("player.audioMenu").performClick()
        onNodeWithText("eng").assertIsDisplayed()
        onNodeWithText("Commentary").performClick()
        assertEquals(listOf(2), audio)
    }

    @Test
    fun volumeSliderCallsBack() = runComposeUiTest {
        show()
        onNodeWithTag("player.volume").performSemanticsAction(SemanticsActions.SetProgress) { assertEquals(true, it(40f)) }
        assertEquals(40, volumes.last())
    }

    @Test
    fun muteAndFullscreenButtons() = runComposeUiTest {
        show()
        onNodeWithTag("player.mute").performClick()
        onNodeWithTag("player.fullscreen").performClick()
        onNodeWithTag("player.playPause").performClick()
        assertEquals(listOf(PlayerAction.ToggleMute, PlayerAction.ToggleFullscreen, PlayerAction.TogglePause), actions)
    }

    @Test
    fun noTracksNoMenus() = runComposeUiTest {
        show(ui.copy(player = ui.player.copy(audioTracks = emptyList(), subtitleTracks = emptyList())))
        onNodeWithTag("player.audioMenu").assertDoesNotExist()
        onNodeWithTag("player.subtitleMenu").assertDoesNotExist()
        onNodeWithTag("player.time").assertExists()
    }

    @Test
    fun rewindAndFastForwardStepLikeTheWebPlayer() = runComposeUiTest {
        show()
        onNodeWithTag("player.rewind").performClick()
        onNodeWithTag("player.fastForward").performClick()
        assertEquals(listOf<PlayerAction>(PlayerAction.SeekBy(-10_000), PlayerAction.SeekBy(30_000)), actions)
    }

    @Test
    fun endsAtIsNowPlusWhatIsLeft() {
        // 30 s left at 23:59:45 UTC ends at 00:00:15: the next minute shown is 12:00 AM.
        assertEquals("Ends at 12:00 AM", endsAtLabel(nowMs = 86_385_000, remainingMs = 30_000, zone = kotlinx.datetime.TimeZone.UTC))
        assertEquals("Ends at 1:39 PM", endsAtLabel(nowMs = 12 * 3_600_000L, remainingMs = 5_969_000, zone = kotlinx.datetime.TimeZone.UTC))
    }

    @Test
    fun theSleepMenuListsTheDurationsAndSelectingOneSetsTheTimer() = runComposeUiTest {
        show()
        onNodeWithContentDescription("Sleep timer").assertIsDisplayed().performClick()
        for (label in listOf("Off", "30 minutes", "1 hour", "2 hours", "3 hours", "4 hours")) onNodeWithText(label).assertIsDisplayed()
        onNodeWithTag("player.sleep.off").assertIsSelected()
        onNodeWithText("2 hours").performClick()
        assertEquals(listOf<Int?>(120), sleeps)
        assertEquals(listOf(true, false), menus)
    }

    @Test
    fun anActiveSleepTimerShowsItsRemainingTimeOnTheButtonAndInTheMenuAndCanBeCancelled() = runComposeUiTest {
        show(ui.copy(sleepDeadlineMs = 1_000_000L + 29 * 60_000 + 30_000))
        onNodeWithTag("player.sleep.badge").assertIsDisplayed().assert(hasText("30m"))
        onNodeWithTag("player.sleepMenu").performClick()
        onNodeWithTag("player.sleep.remaining").assert(hasText("Stops in 30m"))
        onNodeWithTag("player.sleep.off").assertIsNotSelected()
        onNodeWithTag("player.sleep.off").performClick()
        assertEquals(listOf<Int?>(null), sleeps)
    }

    @Test
    fun withoutASleepTimerThereIsNoBadge() = runComposeUiTest {
        show()
        onNodeWithTag("player.sleep.badge").assertDoesNotExist()
    }

    @Test
    fun theRemainingTimeIsFormatted() {
        assertEquals("1h 29m", formatSleepRemaining(89 * 60_000L - 1))
        assertEquals("1h", formatSleepRemaining(60 * 60_000L))
        assertEquals("30m", formatSleepRemaining(29 * 60_000L + 1))
        assertEquals("45s", formatSleepRemaining(45_000))
        assertEquals("0s", formatSleepRemaining(0))
    }

    @Test
    fun theButtonDescribesTheTimeLeft() = runComposeUiTest {
        show(ui.copy(sleepDeadlineMs = 1_000_000L + 29 * 60_000 + 30_000))
        onNodeWithContentDescription("Sleep timer, 30m left").assertIsDisplayed()
    }

    @Test
    fun theChosenDurationIsCheckedWhileATimerRuns() = runComposeUiTest {
        show(ui.copy(sleepDeadlineMs = 1_000_000L + 59 * 60_000 + 30_000, sleepMinutes = 60))
        onNodeWithTag("player.sleepMenu").performClick()
        onNodeWithTag("player.sleep.60").assertIsSelected()
        onNodeWithTag("player.sleep.30").assertIsNotSelected()
        onNodeWithTag("player.sleep.off").assertIsNotSelected()
    }

    @Test
    fun theBadgeCountsDownAsTheClockMoves() = runComposeUiTest {
        var clock = 1_000_000L
        mainClock.autoAdvance = false
        setContent {
            JellyfinTheme {
                PlayerControls(ui.copy(sleepDeadlineMs = clock + 61_000), onAction = {}, onSeekTo = {}, onSelectAudio = {}, onSelectSubtitle = {}, onVolume = {}, now = { clock })
            }
        }
        mainClock.advanceTimeByFrame()
        onNodeWithTag("player.sleep.badge").assert(hasText("2m"))
        clock += 15_000
        mainClock.advanceTimeBy(15_000)
        onNodeWithTag("player.sleep.badge").assert(hasText("46s"))
        clock += 1_000
        mainClock.advanceTimeBy(1_000)
        onNodeWithTag("player.sleep.badge").assert(hasText("45s"))
    }
}
