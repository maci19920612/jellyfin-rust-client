package dev.jellyfinrust.client.ui.player

import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.api.MediaStream
import dev.jellyfinrust.client.platform.NoWindowController
import dev.jellyfinrust.client.platform.WindowController
import dev.jellyfinrust.client.playback.Artwork
import dev.jellyfinrust.client.playback.MediaControls
import dev.jellyfinrust.client.playback.MediaSegment
import dev.jellyfinrust.client.playback.NoMediaControls
import dev.jellyfinrust.client.playback.NowPlaying
import dev.jellyfinrust.client.playback.NowPlayingStatus
import dev.jellyfinrust.client.playback.PlaybackReporting
import dev.jellyfinrust.client.playback.RemoteCommand
import dev.jellyfinrust.client.playback.mediaControlsOutdated
import dev.jellyfinrust.client.playback.PlaybackResolver
import dev.jellyfinrust.client.playback.MenuTrack
import dev.jellyfinrust.client.playback.PlayMethod
import dev.jellyfinrust.client.playback.PlaybackChoice
import dev.jellyfinrust.client.playback.audioMenu
import dev.jellyfinrust.client.playback.streamLabel
import dev.jellyfinrust.client.playback.defaultAudioIndex
import dev.jellyfinrust.client.playback.defaultSubtitleIndex
import dev.jellyfinrust.client.playback.subtitleMenu
import dev.jellyfinrust.client.playback.PlaybackSource
import dev.jellyfinrust.client.playback.RemotePlayback
import dev.jellyfinrust.client.playback.TakenOver
import dev.jellyfinrust.client.playback.listenWhilePlaying
import dev.jellyfinrust.client.playback.ResolvedPlayback
import dev.jellyfinrust.client.playback.SegmentAction
import dev.jellyfinrust.client.playback.SegmentKind
import dev.jellyfinrust.client.playback.defaultAction
import dev.jellyfinrust.client.playback.PlayerState
import dev.jellyfinrust.client.playback.Track
import dev.jellyfinrust.client.playback.Trickplay
import dev.jellyfinrust.client.playback.PlayerStatus
import dev.jellyfinrust.client.playback.VideoPlayer
import dev.jellyfinrust.client.settings.AfterEpisode
import dev.jellyfinrust.client.ui.details.episodeLabel
import dev.jellyfinrust.client.ui.navigation.ScreenModel
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlin.time.Clock

data class PlayerUi(
    /** The title bar's first line: a film's name or an episode's series (see [playerTitles]). */
    val title: String = "",
    /** The line under it: an episode's numbers and name; null when there is none. */
    val episodeTitle: String? = null,
    val player: PlayerState = PlayerState(),
    val controlsVisible: Boolean = true,
    val error: String? = null,
    val fullscreen: Boolean = false,
    /** What is playing is an episode: the screen shows the previous and next episode buttons. */
    val isEpisode: Boolean = false,
    /** The episode before and after the playing one (null: none, or not known yet); the buttons are disabled without them. */
    val previous: EpisodeLink? = null,
    val next: EpisodeLink? = null,
    /** The episode has ended and the one after it is still being looked up: the screen shows that something is on its way. */
    val waitsForNext: Boolean = false,
    /** The episode has ended and the user is asked whether this one plays next; the screen shows the question in place of the player. */
    val asksForNext: EpisodeLink? = null,
    /** The sheets of frames the seek bar previews a position with; null when there are none (also for a download). */
    val trickplay: Trickplay? = null,
    /** The server's audio and subtitle streams of the file, which name the menu's tracks as the web does. */
    val streams: List<MediaStream> = emptyList(),
    /** When the sleep timer ends playback, in epoch ms; null when none is set. */
    val sleepDeadlineMs: Long? = null,
    /** The duration chosen in the sleep menu, in minutes, while a timer runs. */
    val sleepMinutes: Int? = null,
    /** The sleep timer ended playback and the app could not exit: the screen leaves the player. */
    val sleepExpired: Boolean = false,
    /**
     * The audio menu of a transcode, which carries one track: every audio stream of the file, by stream
     * index (the menu entry's id), asking the server for another when chosen. Null when the player has the tracks itself.
     */
    val audioChoices: List<MenuTrack>? = null,
    /** A transcode's embedded subtitles that aren't loaded: the id is `-(stream index + 1)`, and choosing one restarts the stream with it loaded. */
    val unloadedSubtitles: List<MenuTrack> = emptyList(),
    /** The user locked the player: the screen hides the controls and takes no touches (see [PlayerLockLayer]). */
    val locked: Boolean = false,
    /** What can be skipped now (an intro, the credits), which the screen shows a button for; null for nothing. */
    val skip: SkipPrompt? = null,
)

/**
 * The player screen's state: creates the platform player off the UI thread, resolves what to
 * play, hides the controls 3 s after the last mouse movement while playing, and reports playback
 * (start, progress every 10 s while playing, and the end when playback ends or the player closes).
 * It also shows the playback in the system's media controls and takes their commands. None of
 * this needs the screen: it all goes on while the app is in the background.
 */
class PlayerModel(
    itemId: String,
    private val resolver: PlaybackResolver,
    createPlayer: () -> VideoPlayer?,
    private val reporter: PlaybackReporting,
    private val window: WindowController = NoWindowController,
    context: CoroutineContext = Dispatchers.Main,
    private val io: CoroutineContext = Dispatchers.IO,
    /** Where the player is released after the screen closes; the app passes work it waits for at exit. */
    private val cleanup: CoroutineScope = CoroutineScope(io),
    /** Runs before the item is fetched: waits for an earlier playback's stop report, so it resumes where that one ended. */
    private val beforeResolve: suspend () -> Unit = {},
    /** The episodes of the playing episode's series, to find its neighbours; the flag is whether the server can't be reached. */
    private val episodes: suspend (BaseItemDto, offline: Boolean) -> List<BaseItemDto> = { _, _ -> emptyList() },
    /** Whether the server can't be reached; the neighbours are looked up again when it changes, also during a lookup. */
    private val offline: Flow<Boolean> = flowOf(false),
    /** The wall clock the sleep timer counts on (and the media controls' position). */
    private val sleepClock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /** How long a "minute" of the sleep menu is; the platform shortens it in debug builds to test the timer. */
    private val sleepMinuteMs: Long = 60_000L,
    /** Runs after playback ended where the app may be in the background (see [takeControlsAway]): waits (bounded) for the stop report to reach the server. */
    private val afterStop: suspend () -> Unit = {},
    /** Quits the app when the sleep timer ends; false where the platform can't (the player is left instead). */
    private val exitApp: () -> Boolean = { false },
    /** Whether the app is on screen: a sleep timer noticed late doesn't quit it then ([fallAsleep]). */
    private val onScreen: () -> Boolean = { true },
    /** How long such a late timer waits for the app to come on screen; only tests shorten it. */
    private val openingMs: Long = OPENING_MS,
    /** Start the first item from 0:00 whatever its resume point (the details screens' "Restart"). */
    private val restart: Boolean = false,
    /** The system's media controls (notification, lock screen, headset buttons). */
    private val mediaControls: MediaControls = NoMediaControls,
    /** The picture the media controls show for an item, or null; a failure is null too. */
    private val artwork: suspend (BaseItemDto) -> Artwork? = { null },
    /** Leaves the player screen when playback is over ([afterEnd]) or the system ends it ([RemoteCommand.Stop]): no screen may be there to do it. */
    private val leave: () -> Unit = {},
    /** What the user wants to happen when an episode ends, asked at every end. */
    private val afterEpisode: () -> AfterEpisode = { AfterEpisode.PlayNext },
    /**
     * Continues a playback of another device instead of starting the item: stops it there and answers where it was. Null (the
     * answer): it has stopped by itself, and the item starts where the server says. Called once there is a player to go on with.
     */
    private val takeOver: (suspend () -> RemotePlayback?)? = null,
    /** What the user's other devices ask this player for, by way of the server; collected while it plays. */
    commands: Flow<RemoteCommand> = emptyFlow(),
    /** Another device goes on with what played here, and the player is about to be left. */
    private val onTakenOver: (TakenOver) -> Unit = {},
    /** The segments of what plays. Never waited for; a failure (also of an older server, which has no such call) means there are none but those saved with a download. */
    private val segments: suspend (ResolvedPlayback) -> List<MediaSegment> = { emptyList() },
    /** What to do with a kind of segment, asked at every position. */
    private val segmentAction: (SegmentKind) -> SegmentAction = ::defaultAction,
) : ScreenModel(context) {
    private val current = MutableStateFlow(PlayerUi())
    val ui: StateFlow<PlayerUi> = current.asStateFlow()

    private val created = MutableStateFlow<VideoPlayer?>(null)

    /** The player, once created; the surface draws it. */
    val videoPlayer: StateFlow<VideoPlayer?> = created.asStateFlow()

    /** Outside [scope], so the player is released even when the screen closes while it's being created. */
    private val creation: Deferred<VideoPlayer?> = CoroutineScope(io).async { createPlayer() }
    private var hideJob: Job? = null

    /** An audio or subtitle menu is open: its popup gets the mouse, so the controls must stay. */
    private var menuOpen = false

    /** The pointer hovers or drags the seek bar. */
    private var seekBarActive = false
    private var levelSwiping = false

    /** What is playing, once resolved; reporting begins again if the user replays it after the end. */
    private var playing: ResolvedPlayback? = null
    private var reporting = false

    /** The last item that played, for as long as the player lives: [playing] is null between two, and once it is over. */
    private var lastItem: BaseItemDto? = null

    /** The player made the window fullscreen, so leaving the player leaves fullscreen; a choice made elsewhere stays. */
    private var madeFullscreen = false

    /** The last position the player reported while the file was loaded; null until it has loaded. */
    private var lastLoadedPositionMs: Long? = null

    /** The item being played or loading; changes when the user goes to another episode. */
    private var currentId = itemId
    private var neighboursJob: Job? = null

    /** The episode after the playing one, for [afterEnd]; [PlayerUi.next] is what the button shows, an older answer while a new one is on its way. */
    private var nextEpisode: NextEpisode = NextEpisode.Found(null)

    /** The playing item's lookup was made again at its end, which is done once. */
    private var lookupRetried = false

    /** The end that was reported may be none (a lost connection's, see [endedShort]). */
    private var cutShort = false
    private var switchJob: Job? = null

    /** The sleep timer or a stop from another device ended playback: nothing may start it again (the next episode, a replay). */
    private var over = false

    /** What the web would start the playing file on, until each track is chosen (by it or by the user). */
    private var defaults: DefaultTracks? = null
    private val sleepTimer = SleepTimer(scope, sleepClock, ::fallAsleep)

    /** Where the media controls are told things: the screen's thread. */
    private val mainDispatcher: CoroutineContext = context[ContinuationInterceptor] ?: Dispatchers.Main

    /**
     * Opened with the player and not with its first picture: the app is on screen now, and may be left before anything plays.
     * Null while there are none: after a failure, until something plays again, and once the player is closed.
     */
    private var controls: MediaControls.Session? = mediaControls.open(::onRemoteCommand)

    /** The player was closed: the media controls don't come back. */
    private var controlsClosed = false

    /** Media controls that were taken away and stay, paused and deaf, until the stop report is sent; and that wait. */
    private var leaving: MediaControls.Session? = null
    private var leavingJob: Job? = null

    /** The item the media controls show, with its picture once that is loaded. */
    private var shownItem: BaseItemDto? = null
    private var shownArtwork: Artwork? = null
    private var artworkJob: Job? = null

    /** A file was handed to the player, which hasn't said anything of it yet: what it says is still about the last one. */
    private var opening = false

    /** The segments of [segmentsOf], a media source. */
    private var loadedSegments: List<MediaSegment> = emptyList()
    private var segmentsOf: String? = null
    private var segmentsJob: Job? = null

    /** The segment that was skipped last, until the user seeks: the player may land a moment before its end, which doesn't offer it again. */
    private var skippedLast: MediaSegment? = null

    /** The segments that aren't skipped automatically any more: they were, or the user went back into them on purpose. */
    private val skipped = mutableListOf<MediaSegment>()

    /** An automatic skip that the screen tells of for a moment, and where playback was before it. */
    private class AutomaticSkip(val kind: SegmentKind, val fromMs: Long)
    private var justSkipped: AutomaticSkip? = null
    private var justSkippedJob: Job? = null

    /**
     * The user skipped what was left of the file: it counts as played to its end. The player is paused where it was, and what it says
     * of that doesn't count.
     */
    private var skippedToEnd = false

    /**
     * A skip is on its way: while the player buffers or the stream is started again for it, the controls stay as they were. Until it
     * has played on for a moment ([skipArrived]), or for [SKIPPING_MS] at most.
     */
    private var skipping = false
    private var skipArrived = false
    private var skippingJob: Job? = null

    /** What the media controls were last told, and when. */
    private var shown: NowPlaying? = null
    private var shownAtMs = 0L

    init {
        scope.launch { ui.collect { showNowPlaying() } }
        scope.launch { ui.collect { updateSkip() } }
        scope.launch { sleepTimer.deadlineMs.collect { d -> current.update { it.copy(sleepDeadlineMs = d, sleepMinutes = if (d == null) null else it.sleepMinutes) } } }
        scope.launch { start() }
        scope.launch { listenWhilePlaying(ui.map { it.player.status }, commands, ::onServerCommand) }
        scope.launch {
            window.isFullscreen.collect { fs ->
                if (!fs) madeFullscreen = false
                current.update { it.copy(fullscreen = fs) }
            }
        }
    }

    private suspend fun start() {
        val resolving = scope.async {
            beforeResolve()
            val from = if (takeOver != null && creation.await() != null) takeOver.invoke() else null
            if (from != null) return@async resolveTakenOver(from)
            // A restart starts a transcode at 0 too, where the server is asked to start it.
            if (restart) resolver.resolveWith(currentId, PlaybackChoice(startPositionMs = 0)) else resolver.resolve(currentId)
        }
        val player = try {
            creation.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            resolving.cancel()
            return fail(e.message ?: "The video player couldn't start.")
        }
        if (player == null) {
            resolving.cancel()
            return fail(UNSUPPORTED)
        }
        created.value = player
        scope.launch { player.state.collect(::onPlayerState) }
        val resolved = try {
            resolving.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return fail(e.message ?: "Couldn't load this item.")
        }
        // A restart plays from 0:00 but keeps the resume point in [playing]: that is what is reported until it plays.
        present(player, resolved, openAtMs = if (restart) 0 else resolved.startPositionMs)
        scope.launch {
            while (true) {
                delay(PROGRESS_INTERVAL_MS)
                val state = latestPlayerState()
                // Not while it waits for the sound (a phone call): that was reported as a pause when it began.
                if (reporting && state.advances) reportProgress(state, paused = false)
            }
        }
    }

    /** What another device played, from where it was and with its tracks. */
    private suspend fun resolveTakenOver(from: RemotePlayback): ResolvedPlayback {
        currentId = from.item.id // it may have gone on to another episode since it was offered
        val asked = PlaybackChoice(
            audioStreamIndex = from.audioStreamIndex,
            startPositionMs = from.positionMs,
            subtitleStreamIndex = from.subtitleStreamIndex?.takeIf { it >= 0 },
            keepSubtitle = from.subtitleStreamIndex != null,
            tracksOf = from.mediaSourceId,
        )
        val resolved = resolver.resolveWith(currentId, asked)
        val tracks = asked.of(resolved.mediaSourceId)
        carriedAudio = tracks.audioStreamIndex
        carryingSubtitle = tracks.keepSubtitle
        carriedSubtitle = tracks.subtitleStreamIndex
        return resolved.copy(startPositionMs = from.positionMs)
    }

    /** Opens what was resolved, reports its start and looks up the episodes around it. */
    private fun present(player: VideoPlayer, resolved: ResolvedPlayback, openAtMs: Long = resolved.startPositionMs) {
        val transcoding = resolved.playMethod == PlayMethod.Transcode
        // A transcode has the one audio track it was asked for: the file's others are chosen by asking again.
        val audioChoices = if (transcoding) resolved.streams.filter { it.type == "Audio" }.takeIf { it.size > 1 }?.map {
            MenuTrack(it.index, streamLabel(it), selected = it.index == resolved.audioStreamIndex, streamIndex = it.index)
        } else null
        val unloaded = resolved.unloadedSubtitles.map { MenuTrack(-(it.index + 1), streamLabel(it), selected = false, streamIndex = it.index) }
        showInControls(resolved.item)
        val (title, episodeTitle) = playerTitles(resolved.item)
        current.update { it.copy(title = title, episodeTitle = episodeTitle, isEpisode = resolved.item.type == "Episode", previous = null, next = null, trickplay = resolved.trickplay, streams = resolved.streams, audioChoices = audioChoices, unloadedSubtitles = unloaded) }
        // A transcode counts from where the server started it.
        player.open(resolved.source, resolved.subtitles, (openAtMs - resolved.streamOffsetMs).coerceAtLeast(0))
        playing = resolved
        lastItem = resolved.item
        opening = true
        openedAtMs = openAtMs
        // After a restart of the stream the user's subtitle stays (off included); otherwise the web's preferences pick it.
        val subtitle = if (carryingSubtitle) carriedSubtitle else defaultSubtitleIndex(resolved.streams, resolved.subtitlePrefs)
        val subtitleCarried = carryingSubtitle
        carryingSubtitle = false
        val audioCarried = carriedAudio != null
        val audio = resolved.streams.firstOrNull { it.type == "Audio" && it.index == carriedAudio }?.index ?: defaultAudioIndex(resolved.streams)
        carriedAudio = null
        val wanted = DefaultTracks(if (transcoding) null else audio, subtitle, audioCarried = audioCarried, subtitleCarried = subtitleCarried)
        defaults = wanted
        forgetSeek()
        lastLoadedPositionMs = null // a late state of the file that was playing before isn't this one's position
        beginReport(resolved.startPositionMs)
        lookupRetried = false
        cutShort = false
        skippedToEnd = false
        loadNeighbours(resolved.item)
        loadSegments(resolved)
        showNowPlaying() // also when nothing on screen changed with it: controls that came back after a failure show nothing yet
    }

    /** The media controls are there again after they were taken away, unless the player was closed. */
    private fun reopenControls() {
        if (controls != null || controlsClosed) return
        closeLeaving() // one playback is shown at a time: the one that is over makes way now
        controls = mediaControls.open(::onRemoteCommand)
    }

    /** The media controls show [item] from now on; its picture follows when it has loaded. A restarted stream's item keeps the one it has. */
    private fun showInControls(item: BaseItemDto) {
        // A failure took them away, and the user started something from the player screen: they are back with what plays.
        reopenControls()
        if (shownItem?.id == item.id) return
        shownItem = item
        shownArtwork = null
        artworkJob?.cancel()
        artworkJob = scope.launch {
            shownArtwork = artwork(item) ?: return@launch
            showNowPlaying()
        }
    }

    /** Tells the media controls what plays, when that is not what they show already (see [mediaControlsOutdated]). */
    private fun showNowPlaying() {
        val item = shownItem ?: return
        val controls = controls ?: return
        val ui = current.value
        val next = nowPlaying(
            item, shownArtwork, ui.player, failed = ui.error != null,
            starting = switchJob?.isActive == true || reopenJob?.isActive == true || opening,
            hasPrevious = ui.previous != null, hasNext = ui.next != null, continues = !over && whatFollows().goesOn,
        )
        val now = sleepClock()
        if (!mediaControlsOutdated(shown, now - shownAtMs, next)) return
        shown = next
        shownAtMs = now
        controls.update(next)
    }

    /** A command from the system's media controls, on the main thread: it does what the same control on screen does. */
    private fun onRemoteCommand(command: RemoteCommand) {
        if (controls == null) return
        if (command is RemoteCommand.SeekTo) return seekTo(command.ms)
        if (command == RemoteCommand.Stop) return stopAndLeave()
        val action = remotePlayerAction(command, current.value.player.status) ?: return
        onAction(action)
    }

    /**
     * A command from another device of the user, on the main thread. It works without media controls, and a pause is
     * answered with a report of where playback is, also when it was paused already: the other device may go on from there.
     */
    private fun onServerCommand(command: RemoteCommand) {
        when (command) {
            RemoteCommand.Stop, is RemoteCommand.TakenOver -> {
                if (over) return // it is ending already: leaving now would keep the sleep timer from ending the app
                if (command is RemoteCommand.TakenOver) onTakenOver(TakenOver(lastItem?.let(::shortTitle), command.by))
                over = true
                neighboursJob?.cancel() // its answer may be waited for, to go on with
                sleepTimer.cancel() // as when the player is closed: the app stays
                val inControls = controls != null
                stopKeepingControls()
                // Unlike for the system's stop there is time: leaving releases the player, and on iOS it is what keeps the app
                // running in the background until the report is sent.
                scope.launch {
                    awaitStopReport(inControls)
                    leave()
                }
            }
            RemoteCommand.Pause -> if (reporting) {
                created.value?.let { setPaused(it, true) }
                reportProgress(latestPlayerState(), paused = true)
            }
            else -> onRemoteCommand(command)
        }
    }

    /**
     * Playback is over (its end, with nothing to follow or nothing wanted), or the system ends it (the app was removed from the
     * recent apps): as [close], and no screen may be there to leave the player. The media controls are
     * what keeps the app alive now, so they stay until the stop report has reached the server (see
     * [takeControlsAway]).
     */
    private fun stopAndLeave() {
        stopKeepingControls()
        leave()
    }

    /**
     * Ends playback for good where the app may be in the background (its end, the system's stop, the
     * sleep timer): the end is reported and the sound stops at once, and the media controls go when the
     * report is sent, not before (see [takeControlsAway]).
     */
    private fun stopKeepingControls() {
        switchJob?.cancel() // nothing starts after it
        reopenJob?.cancel()
        endReport(latestPlayerState(), ended = false)
        created.value?.stop()
        leaveFullscreenIfMine()
        controlsClosed = true
        takeControlsAway()
    }

    /** The user closes the player, on screen: the media controls go at once. */
    private fun closeControls() {
        controlsClosed = true
        val open = controls ?: return
        forgetControls()
        open.close()
    }

    /** The media controls are no longer told or asked anything; whoever calls this closes them. */
    private fun forgetControls() {
        controls = null
        artworkJob?.cancel()
        shownItem = null // its picture is asked for again if it is shown again
        shownArtwork = null
        shown = null
    }

    /**
     * Nothing plays and nothing will by itself (the end, the question at an episode's end, a failure, the sleep timer, the system's stop), so the
     * media controls go away now and not with the screen: the app may be in the background, where
     * they would offer a play button that does nothing and keep the app alive. But there they are
     * also all that keeps the app alive (and on the network) while the stop report is on its way: so
     * they stay, paused and deaf, until it has reached the server ([afterStop] bounds the wait), which
     * is at once when nothing is on its way. [showInControls] brings them back when something plays again.
     */
    private fun takeControlsAway() {
        val open = controls ?: return
        val last = shown
        // Where the controls have counted to by themselves since they were last told a position.
        val at = if (last?.status == NowPlayingStatus.Playing) last.positionMs + (sleepClock() - shownAtMs).coerceAtLeast(0) else last?.positionMs ?: 0
        forgetControls()
        if (last != null && last.status != NowPlayingStatus.Paused) {
            open.update(last.copy(status = NowPlayingStatus.Paused, positionMs = if (last.durationMs > 0) at.coerceAtMost(last.durationMs) else at))
        }
        leaving = open
        // Not in [scope]: the wait goes on when the screen is left meanwhile.
        leavingJob = cleanup.launch(mainDispatcher, CoroutineStart.UNDISPATCHED) {
            try {
                afterStop()
            } finally {
                closeLeaving(open)
            }
        }
    }

    /** Closes the controls that waited for a stop report, unless they are closed already. */
    private fun closeLeaving(open: MediaControls.Session? = leaving) {
        if (open == null || leaving !== open) return
        leaving = null
        open.close()
    }

    /** Looked up per episode and again whenever [offline] changes (an answer already on its way is dropped; [offline] already reports changes only); when the series can't be listed, the buttons stay disabled, but for a previous episode that is downloaded. */
    private fun loadNeighbours(item: BaseItemDto) {
        neighboursJob?.cancel()
        nextEpisode = NextEpisode.Found(null)
        if (item.type != "Episode") return
        nextEpisode = NextEpisode.LookingUp
        neighboursJob = scope.launch {
            offline.collectLatest { off ->
                nextEpisode = NextEpisode.LookingUp
                var failed = false
                val found = try {
                    episodeNeighbours(episodes(item, off), item)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    if (e is SeriesListFailed) episodeNeighbours(e.downloaded, item) else EpisodeNeighbours.None
                }
                nextEpisode = if (failed) NextEpisode.Unknown else NextEpisode.Found(found.next)
                current.update { it.copy(previous = found.previous, next = found.next) }
                updateSkip() // the button says whether the next episode follows
                if (current.value.waitsForNext) goOnAfterEnd()
            }
        }
    }

    private fun whatFollows(): AfterEnd = afterEnd(nextEpisode, lookupRetried, cutShort, afterEpisode())

    /** What played has come to its end, or the lookup that was waited for there is over: does what [afterEnd] says. */
    private fun goOnAfterEnd() {
        val item = playing?.item ?: return // the end of the one that is being left for another, or for the same stream again
        if (over) return // the sleep timer, or the stop from another device, ends the playback itself
        when (val then = whatFollows()) {
            is AfterEnd.PlayNext -> switchTo(then.link) // plays on, as the web player does
            is AfterEnd.Ask -> askForNext(then.link)
            AfterEnd.Wait -> current.update { it.copy(waitsForNext = true) }
            AfterEnd.LookUpAgain -> {
                lookupRetried = true
                current.update { it.copy(waitsForNext = true) }
                loadNeighbours(item)
            }
            AfterEnd.Leave -> stopAndLeave()
            AfterEnd.Stay -> current.update { it.copy(waitsForNext = false) }
        }
    }

    /**
     * Playback stops here, and the user is asked whether [link] plays. Nothing goes on by itself, on screen or in the
     * background, so the media controls go away ([takeControlsAway]); they come back with the answer ([playAskedFor]).
     * The question waits for as long as the app lives, or until the sleep timer runs out ([fallAsleep]).
     */
    private fun askForNext(link: EpisodeLink) {
        neighboursJob?.cancel()
        playing = null // it is over: whatever the player still says of it starts nothing again
        created.value?.stop() // it may be a long wait: on Android the decoder and the device's sound are given back meanwhile
        current.update { it.copy(waitsForNext = false, asksForNext = link) }
        takeControlsAway()
    }

    /**
     * The user answered the question ([PlayerUi.asksForNext]) with yes; for no, the screen closes the player. The media
     * controls are back at once and not when the episode has loaded: the app is on screen now, and may be left before that.
     */
    fun playAskedFor() {
        val next = current.value.asksForNext ?: return
        sleepTimer.cancelOverdue()
        reopenControls()
        switchTo(next)
    }

    /**
     * Goes to another episode in the same player: reports the end of this one (where it stopped)
     * and opens the other from the start, without waiting for the report to reach the server: the
     * reporter sends its reports in order, and nothing the new episode needs is in this one. Both
     * buttons are disabled meanwhile.
     */
    private fun switchTo(link: EpisodeLink?) {
        val player = created.value ?: return
        if (over || link == null || switchJob?.isActive == true) return
        skippedToEnd = false
        forgetSkipping()
        reopenPaused = null
        forgetSegments()
        reopenJob?.cancel()
        pendingChoice = null
        reopenTargetMs = null
        forgetSeek()
        carryingSubtitle = false // the other episode's subtitle comes from the preferences, not from this one's choice
        carriedSubtitle = null
        endReport(latestPlayerState(), ended = false)
        neighboursJob?.cancel()
        playing = null
        defaults?.giveUp?.cancel()
        defaults = null
        lastLoadedPositionMs = null
        currentId = link.id
        player.stop()
        current.update { it.copy(previous = null, next = null, waitsForNext = false, asksForNext = null, trickplay = null, streams = emptyList(), error = null, controlsVisible = true) }
        switchJob = scope.launch {
            val resolved = try {
                resolver.resolveWith(link.id, PlaybackChoice(startPositionMs = 0)) // a transcode starts at 0 too, not at the episode's resume point
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@launch fail(e.message ?: "Couldn't load this item.")
            }
            // As the web: a switched-to episode starts over. mpv keeps its pause across loadfile, so unpause first.
            player.setPaused(false)
            present(player, resolved.copy(startPositionMs = 0))
        }
    }

    private fun beginReport(startPositionMs: Long) {
        val resolved = playing ?: return
        tellTracks(latestPlayerState())
        reporter.begin(resolved.item, resolved.mediaSourceId, storeLocally = resolved.source is PlaybackSource.Local, startPositionMs, resolved.playMethod, resolved.playSessionId)
        reporting = true
    }

    private fun endReport(state: PlayerState, ended: Boolean) {
        if (!reporting) return
        reporting = false
        tellTracks(state)
        reporter.end(reportablePosition(state), state.durationMs, ended)
    }

    private fun reportProgress(state: PlayerState, paused: Boolean) {
        tellTracks(state)
        reporter.progress(reportablePosition(state), state.durationMs, paused)
    }

    /** Tells the reporter the tracks in use; those that playback is about to start on count already. */
    private fun tellTracks(state: PlayerState) {
        val p = playing ?: return reporter.tracks(null, null)
        val wanted = defaults
        val subtitle = if (wanted?.subtitleDone == false) Chosen(wanted.subtitle) else subtitleInUse(p, state)
        reporter.tracks(
            audio = if (wanted?.audioDone == false) wanted.audio else audioInUse(p, state),
            subtitle = subtitle?.let { it.index ?: SUBTITLES_OFF },
        )
    }

    /**
     * Only a loaded file's position is where the user is. Otherwise (still loading, or failed) report
     * the last loaded position, or the resume point if it never loaded, so closing early or a
     * failure never moves the server's position back.
     */
    private fun reportablePosition(state: PlayerState): Long =
        if (state.status.isLoaded()) state.positionMs else lastLoadedPositionMs ?: playing?.startPositionMs ?: state.positionMs

    private fun PlayerStatus.isLoaded() =
        this == PlayerStatus.Playing || this == PlayerStatus.Paused || this == PlayerStatus.Buffering || this == PlayerStatus.Ended

    /** The player's own state is newer than [ui]'s copy, which is updated a moment later. */
    private fun latestPlayerState(): PlayerState = created.value?.state?.value?.let(::inFile) ?: current.value.player

    /** What a transcode's player says in the file's terms: its time plus where it started, and the file's length (the player only knows what was sent so far). */
    private fun inFile(raw: PlayerState): PlayerState {
        val p = playing ?: return raw
        if (p.playMethod != PlayMethod.Transcode) return raw
        val length = (p.item.runTimeTicks ?: 0) / 10_000
        return raw.copy(positionMs = raw.positionMs + p.streamOffsetMs, durationMs = if (length > 0) length else raw.durationMs + p.streamOffsetMs)
    }

    /** A seek the player was asked for and hasn't made yet: from where (null: a stream just opened there) to where in the file. */
    private class PendingSeek(val fromMs: Long?, val targetMs: Long) {
        /** [positionMs] is past the seek: near the target, and nearer to it than to where the seek began. */
        fun reachedBy(positionMs: Long): Boolean {
            val off = abs(positionMs - targetMs)
            return off <= SEEK_ARRIVED_MS && (fromMs == null || off <= abs(positionMs - fromMs))
        }
    }

    private var pendingSeek: PendingSeek? = null
    private var pendingSeekTimeout: Job? = null

    /** Shows [targetMs] from now on, until the player reports a position there: until then it still reports the old one, and the seek bar would jump back. */
    private fun showSeek(fromMs: Long?, targetMs: Long) {
        pendingSeek = PendingSeek(fromMs, targetMs)
        pendingSeekTimeout?.cancel()
        pendingSeekTimeout = scope.launch {
            delay(SEEK_TIMEOUT_MS)
            pendingSeek = null // it failed, or landed far away
            showPosition()
        }
        showPosition()
    }

    private fun forgetSeek() {
        pendingSeek = null
        pendingSeekTimeout?.cancel()
    }

    private fun showPosition() {
        val shown = withSeekTarget(latestPlayerState())
        current.update { it.copy(player = it.player.copy(positionMs = shown.positionMs, durationMs = shown.durationMs)) }
    }

    /** [state] with the position a seek is going to, while the player isn't there yet; a restarting stream's player doesn't know the file's length either. */
    private fun withSeekTarget(state: PlayerState): PlayerState {
        reopenTargetMs?.let { return state.copy(positionMs = it, durationMs = reopenLengthMs ?: state.durationMs) }
        return pendingSeek?.let { state.copy(positionMs = it.targetMs) } ?: state
    }

    /** Where a restart for another track begins: where a seek on its way is going, else where playback is. */
    private fun positionToRestartAt(): Long = pendingSeek?.targetMs ?: lastLoadedPositionMs ?: latestPlayerState().positionMs

    /** Seeks the player to [playerMs] of what it plays, which is [targetMs] of the file. */
    private fun seekPlayer(player: VideoPlayer, playerMs: Long, targetMs: Long) {
        val from = latestPlayerState().positionMs
        // So short a seek can't be told from playing on, and needs no hiding.
        if (abs(targetMs - from) < SHORT_SEEK_MS) forgetSeek() else showSeek(from, targetMs.coerceAtLeast(0))
        player.seekTo(playerMs)
    }

    /** Seeks to [ms] of the file. A transcode only has a part of it: the player seeks inside that, and beyond it the server is asked to start there. */
    private fun seekInFile(ms: Long) {
        val player = created.value ?: return
        if (switchJob?.isActive == true) return // meant for the episode that is leaving
        if (skippedToEnd) {
            // Back from the end, where the player was only paused.
            skippedToEnd = false
            current.update { it.copy(waitsForNext = false) }
            setPaused(player, false)
        }
        // A restart is on its way: the seek moves it (the player is stopped, and a seek made to it would be lost).
        if (reopenJob?.isActive == true) return reopen(PlaybackChoice(startPositionMs = ms.coerceAtLeast(0)), ms.coerceAtLeast(0), SEEK_DEBOUNCE_MS)
        val p = playing
        if (p == null || p.playMethod != PlayMethod.Transcode) return seekPlayer(player, ms, ms)
        val rel = ms - p.streamOffsetMs
        val sent = player.state.value.durationMs
        // Media3 drops a side-loaded subtitle's cue once it has seeked inside the stream: with one on, the stream is started afresh.
        val subtitleOn = player.losesSideloadedCuesOnSeek && subtitleInUse(p, current.value.player)?.index != null
        if (rel >= 0 && rel < sent - TRANSCODE_EDGE_MS && !subtitleOn) seekPlayer(player, rel, ms) else reopen(PlaybackChoice(startPositionMs = ms.coerceAtLeast(0)), ms.coerceAtLeast(0), SEEK_DEBOUNCE_MS)
    }

    private class DefaultTracks(
        val audio: Int?,
        val subtitle: Int?,
        /** Each was chosen by the user (on another device, or before a restart of the stream) and not picked for them; false once they pick another. */
        var audioCarried: Boolean,
        var subtitleCarried: Boolean,
    ) {
        var audioDone = audio == null
        var subtitleDone = subtitle == null

        /** Ends the hunt for the subtitle a while after the tracks are known; see [DEFAULTS_WAIT_MS]. */
        var giveUp: Job? = null

        /** The subtitle tracks last looked through, so an unchanged list isn't looked through again. */
        var lastSubtitles: List<Track>? = null
    }

    /**
     * The player opens with subtitles off and its own pick of audio. Once the tracks are known,
     * start on the audio the web would (the default-flagged one, else the first) and on the
     * subtitle the user's preferences ask for, if any; an external subtitle may only turn up later.
     * A track the user picked first is not overridden.
     */
    private fun applyDefaults(state: PlayerState) {
        val wanted = defaults ?: return
        val resolved = playing ?: return
        val streams = resolved.streams
        val player = created.value ?: return
        if (!wanted.audioDone) {
            val menu = audioMenu(streams, state.audioTracks)
            if (menu.isNotEmpty()) {
                wanted.audioDone = true
                menu.firstOrNull { it.streamIndex == wanted.audio }?.takeIf { !it.selected }?.let { player.selectAudio(it.id) }
            }
        }
        val tracksKnown = state.audioTracks.isNotEmpty() || state.subtitleTracks.isNotEmpty()
        if (!wanted.subtitleDone && wanted.giveUp == null && tracksKnown) {
            // From when the tracks are known, not from the open: a slow file may take longer than that to load.
            wanted.giveUp = scope.launch {
                delay(DEFAULTS_WAIT_MS)
                wanted.subtitleDone = true
            }
        }
        if (!wanted.subtitleDone && state.subtitleTracks != wanted.lastSubtitles) {
            wanted.lastSubtitles = state.subtitleTracks
            val entry = subtitleMenu(streams, state.subtitleTracks).firstOrNull { it.streamIndex == wanted.subtitle }
            when {
                entry != null -> {
                    wanted.subtitleDone = true
                    if (!entry.selected) player.selectSubtitle(entry.id)
                }
                // Every external file has loaded (the tracks are known) and it is not among them: it isn't coming.
                tracksKnown && state.subtitleTracks.count { it.external } >= resolved.subtitles.size -> wanted.subtitleDone = true
            }
        }
    }

    /** The item that already moved from direct play to a transcode after a decode failure: it does that once. */
    private var fellBackItem: String? = null

    /** Where in the file the playing item was last opened (a restart opens at 0 though its resume point is later). */
    private var openedAtMs = 0L

    /**
     * The device can't decode the file it was given as it is: play the server's transcode of it from where it got
     * (the resume point if nothing played), instead of showing an error. Only once per item, and only for a direct play.
     */
    private fun fallBackToTranscode(state: PlayerState): Boolean {
        val was = playing ?: return false
        if (!state.decodeFailure || state.status != PlayerStatus.Error) return false
        if (was.playMethod == PlayMethod.Transcode || was.source is PlaybackSource.Local || fellBackItem == currentId || over) return false
        fellBackItem = currentId
        forgetSkipping() // it is no skip that starts this stream
        val at = lastLoadedPositionMs ?: openedAtMs // not the resume point: a restart opened at 0
        reopen(PlaybackChoice(afterDecodeFailure = true, startPositionMs = at), at)
        return true
    }

    private class Chosen(val index: Int?)

    /** The audio stream playing: a transcode's, else the file's stream behind the player's selected track. */
    private fun audioInUse(p: ResolvedPlayback, state: PlayerState): Int? =
        if (p.playMethod == PlayMethod.Transcode) p.audioStreamIndex else audioMenu(p.streams, state.audioTracks).firstOrNull { it.selected }?.streamIndex

    /** The subtitle stream in use (null index: off), or null when the player's tracks aren't known yet and nothing can be said. */
    private fun subtitleInUse(p: ResolvedPlayback, state: PlayerState): Chosen? {
        if (state.audioTracks.isEmpty() && state.subtitleTracks.isEmpty()) return null
        return Chosen(subtitleMenu(p.streams, state.subtitleTracks).firstOrNull { it.selected }?.streamIndex)
    }

    private var carryingSubtitle = false
    private var carriedSubtitle: Int? = null

    /** The audio stream another device played, for what is opened next. */
    private var carriedAudio: Int? = null

    /** The restart of the stream that is on its way (or waiting out its debounce), with what it asks for; null when none. */
    private var reopenJob: Job? = null
    private var pendingChoice: PlaybackChoice? = null

    /**
     * Whether what played was paused when the restart began, as it is again after it. Kept until the new stream plays or is paused: another
     * restart before that can't tell from the player, which only loads. Null without a restart.
     */
    private var reopenPaused: Boolean? = null
    private var pendingNeighbours: PlayerUi? = null

    /** Where in the file the restart on its way is going; further seeks count from it, not from the stopped player. */
    private var reopenTargetMs: Long? = null

    /** The file's length, taken when the restart began: the stopped player then publishes its own timeline (the part sent so far), which is no length of the file. */
    private var reopenLengthMs: Long? = null

    /**
     * Asks the resolver again with [base] and opens the answer at [atMs], ending the report of what played and starting one of what plays now.
     * While one is on its way a new call moves it (the earlier one is dropped before it opens anything) instead of starting another;
     * [debounceMs] waits for a burst of seeks to end.
     */
    private fun reopen(base: PlaybackChoice, atMs: Long, debounceMs: Long = 0) {
        val player = created.value ?: return
        if (switchJob?.isActive == true) return
        val pending = pendingChoice
        val choice: PlaybackChoice
        if (reopenJob?.isActive == true && pending != null) {
            reopenJob?.cancel()
            choice = pending.copy(
                startPositionMs = atMs,
                audioStreamIndex = base.audioStreamIndex ?: pending.audioStreamIndex,
                keepSubtitle = if (base.keepSubtitle) true else pending.keepSubtitle,
                subtitleStreamIndex = if (base.keepSubtitle) base.subtitleStreamIndex else pending.subtitleStreamIndex,
            )
        } else {
            val keep = current.value
            pendingNeighbours = keep
            reopenPaused = reopenPaused ?: (keep.player.status == PlayerStatus.Paused)
            reopenLengthMs = latestPlayerState().durationMs.takeIf { it > 0 }
            // What the user has stays: the audio and subtitle in use (a subtitle only when the tracks are known, else the preferences pick it).
            val resolvedNow = playing
            // A track that was carried here counts whatever the player says: it may not have it yet, or have failed before it did.
            val subtitle = defaults?.takeIf { it.subtitleCarried }?.let { Chosen(it.subtitle) } ?: resolvedNow?.let { subtitleInUse(it, keep.player) }
            choice = base.copy(
                audioStreamIndex = base.audioStreamIndex ?: defaults?.takeIf { it.audioCarried }?.audio ?: resolvedNow?.let { audioInUse(it, keep.player) },
                keepSubtitle = base.keepSubtitle || subtitle != null,
                subtitleStreamIndex = if (base.keepSubtitle) base.subtitleStreamIndex else subtitle?.index,
            )
            endReport(latestPlayerState(), ended = false)
            defaults?.giveUp?.cancel()
            defaults = null
            playing = null
            lastLoadedPositionMs = null
            player.stop()
            current.update { it.copy(waitsForNext = false, error = null, controlsVisible = it.controlsVisible || !skipping) }
        }
        carryingSubtitle = choice.keepSubtitle
        carriedSubtitle = choice.subtitleStreamIndex
        pendingChoice = choice
        reopenTargetMs = atMs
        forgetSeek() // the restart's target is shown instead
        showPosition()
        val keepNeighbours = pendingNeighbours
        reopenJob = scope.launch {
            if (debounceMs > 0) delay(debounceMs)
            val resolved = try {
                resolver.resolveWith(currentId, choice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pendingChoice = null
                reopenTargetMs = null
                return@launch fail(e.message ?: "Couldn't load this item.")
            }
            pendingChoice = null
            reopenTargetMs = null
            present(player, resolved.copy(startPositionMs = atMs), openAtMs = atMs)
            if (reopenPaused == true) player.setPaused(true) // mpv still is; Media3 plays whatever it opens
            showSeek(fromMs = null, targetMs = atMs)
            if (keepNeighbours != null) current.update { it.copy(previous = keepNeighbours.previous, next = keepNeighbours.next) }
        }
    }

    /** Asks for the segments of what was opened, unless it is the same file again (a restarted stream). An answer that comes after something else was opened is dropped. Those of a download are there at once. */
    private fun loadSegments(resolved: ResolvedPlayback) {
        val source = resolved.mediaSourceId ?: resolved.item.id
        if (segmentsOf == source) return
        forgetSegments()
        segmentsOf = source
        loadedSegments = resolved.savedSegments
        segmentsJob = scope.launch {
            loadedSegments = try {
                segments(resolved)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                segmentsOf = null // a restart of the stream asks again
                return@launch
            }
            updateSkip()
        }
    }

    private fun forgetSegments() {
        segmentsJob?.cancel()
        segmentsOf = null
        loadedSegments = emptyList()
        skipped.clear()
        forgetSkip()
    }

    /** What can be skipped where playback is, or where a seek on its way is going. */
    private fun skippable(): Skippable? {
        val ui = current.value
        val status = ui.player.status
        val plays = status == PlayerStatus.Playing || status == PlayerStatus.Paused || status == PlayerStatus.Buffering
        if (!plays || playing == null || opening || over || skippedToEnd || ui.error != null) return null
        val at = ui.player.positionMs
        val landing = skippedLast?.takeIf { at >= it.endMs - LANDING_MS }
        return skippableAt(loadedSegments.filter { it != landing }, at, fileLengthMs(ui.player), segmentAction, skipped)
    }

    /** The file's length, or 0 when nobody knows it: of a transcode the player only says what was sent so far, which is no end to skip to. */
    private fun fileLengthMs(state: PlayerState): Long {
        val p = playing
        return if (p?.playMethod == PlayMethod.Transcode && (p.item.runTimeTicks ?: 0) <= 0) 0 else state.durationMs
    }

    /**
     * Runs at every position, in the background too; the screen hears of it only when the button changes. What is skipped
     * automatically goes once it plays: a paused player stays where the user put it.
     */
    private fun updateSkip() {
        val now = skippable()
        if (now?.automatic == true && current.value.player.advances) return skipAutomatically(now)
        val prompt = justSkipped?.let { SkipPrompt(it.kind, done = true) }
            ?: now?.takeIf { !it.automatic }?.let { SkipPrompt(it.segment.kind, toNextEpisode = it.endsPlayback && whatFollows() is AfterEnd.PlayNext) }
        current.update { if (it.skip == prompt) it else it.copy(skip = prompt) }
    }

    /**
     * Skips what the button on screen offers, for the S key too: without a button (while the screen says what was skipped, or paused
     * in something that goes automatically) it does nothing. It doesn't show the controls, and a paused player stays paused.
     */
    private fun skipSegment() {
        if (current.value.skip?.done != false) return
        skip(skippable() ?: return)
        updateSkip()
    }

    private fun skip(now: Skippable) {
        forgetSkip()
        skippedLast = now.segment
        skipped += now.segment
        if (now.endsPlayback) {
            skipToEnd(current.value.player.durationMs)
        } else {
            beginSkipping()
            seekInFile(now.toMs)
        }
    }

    private fun skipAutomatically(now: Skippable) {
        val from = current.value.player.positionMs
        skip(now)
        if (!now.endsPlayback) {
            justSkipped = AutomaticSkip(now.segment.kind, from)
            justSkippedJob = scope.launch {
                delay(JUST_SKIPPED_MS)
                justSkipped = null
                updateSkip()
            }
        }
        updateSkip() // another one may follow
    }

    /** Goes back to where the automatic skip began. The segment has its button then: it isn't skipped by itself again. */
    private fun undoSkip() {
        val from = justSkipped?.fromMs ?: return
        forgetSkip()
        beginSkipping()
        seekInFile(from)
        updateSkip()
    }

    private fun forgetSkip() {
        skippedLast = null
        justSkipped = null
        justSkippedJob?.cancel()
    }

    /** The user seeks to [toMs]: a segment they go back into is one they want to see. */
    private fun onUserSeek(toMs: Long) {
        forgetSkip()
        forgetSkipping()
        if (toMs < current.value.player.positionMs) skipped += loadedSegments.filter { toMs >= it.startMs && toMs < it.endMs }
    }

    private fun beginSkipping() {
        skipping = true
        skipArrived = false
        endSkippingIn(SKIPPING_MS)
    }

    private fun endSkippingIn(ms: Long) {
        skippingJob?.cancel()
        skippingJob = scope.launch {
            delay(ms)
            endSkipping()
        }
    }

    /** From here on the player's buffering shows the controls again; also what it is in the middle of. */
    private fun endSkipping() {
        if (!skipping) return
        forgetSkipping()
        if (current.value.player.status.isOnItsWay()) current.update { it.copy(controlsVisible = true) }
    }

    private fun forgetSkipping() {
        skipping = false
        skippingJob?.cancel()
    }

    /** The player may buffer once more just after it arrived, which is still the skip's. */
    private fun watchSkipping(status: PlayerStatus) {
        if (!skipping) return
        val arrived = status == PlayerStatus.Playing && pendingSeek == null && !opening && reopenJob?.isActive != true
        if (arrived == skipArrived) return
        skipArrived = arrived
        endSkippingIn(if (arrived) SKIP_SETTLED_MS else SKIPPING_MS)
    }

    private fun PlayerStatus.isOnItsWay() = this == PlayerStatus.Idle || this == PlayerStatus.Loading || this == PlayerStatus.Buffering

    /** Pauses or plays. A restarted stream that still loads is told too, and so is the next one if it is restarted again. */
    private fun setPaused(player: VideoPlayer, paused: Boolean) {
        if (reopenPaused != null) reopenPaused = paused
        player.setPaused(paused)
    }

    /**
     * Ends the playback here as if it had played to its end: what follows is what [afterEnd] says, and the whole length is reported, so the
     * server counts it as watched. The player doesn't seek there: a transcode would be started for its last second.
     */
    private fun skipToEnd(lengthMs: Long) {
        created.value?.pauseAtEnd()
        skippedToEnd = true
        forgetSkipping()
        forgetSeek()
        val ended = latestPlayerState().copy(status = PlayerStatus.Ended, positionMs = lengthMs, durationMs = lengthMs)
        hideJob?.cancel()
        current.update { it.copy(player = ended, controlsVisible = true) }
        endReport(ended, ended = true)
        cutShort = false
        goOnAfterEnd()
    }

    private fun onPlayerState(raw: PlayerState) {
        if (skippedToEnd) return
        if (raw.status == PlayerStatus.Loading || raw.status == PlayerStatus.Buffering || raw.status == PlayerStatus.Playing || raw.status == PlayerStatus.Error) opening = false
        if (fallBackToTranscode(raw)) return
        val state = inFile(raw)
        applyDefaults(state)
        // While switching ([playing] is null) a loaded state is the old file's: it is no position of the next.
        if (state.status.isLoaded() && playing != null) lastLoadedPositionMs = state.positionMs
        val previous = current.value.player.status
        val waited = current.value.player.let { it.status == PlayerStatus.Playing && it.waitsForSound }
        if (pendingSeek?.reachedBy(state.positionMs) == true || state.status == PlayerStatus.Error) forgetSeek()
        val shown = withSeekTarget(state)
        current.update {
            it.copy(player = shown, waitsForNext = it.waitsForNext && state.status == PlayerStatus.Ended, error = if (state.status == PlayerStatus.Error) state.error ?: PLAYBACK_FAILED else it.error)
        }
        if (state.status == PlayerStatus.Error) {
            // Reported now and not when the player is closed: in the background the app may be gone before the user is back.
            endReport(state, ended = false)
            takeControlsAway()
        }
        watchSkipping(state.status)
        // The restarted stream is there, and the player itself says from now on whether it is paused.
        val started = state.status == PlayerStatus.Playing || state.status == PlayerStatus.Paused || state.status == PlayerStatus.Error
        if (started && !opening && playing != null && reopenJob?.isActive != true) reopenPaused = null
        // Something else took the sound for a moment (a phone call), or gave it back: the server is told as of a pause and its
        // end, so the session doesn't say "playing" for as long as the call lasts. The screen shows what it did before.
        val waits = state.status == PlayerStatus.Playing && state.waitsForSound
        if (waits != waited && reporting && state.status == PlayerStatus.Playing) reportProgress(state, paused = waits)
        if (state.status == previous) return
        when (state.status) {
            PlayerStatus.Ended -> {
                // Where a seek is going counts: the player may be there, and at the end, before it has said so.
                endReport(shown, ended = true)
                // A download has no connection to lose; without sound it may still be stopped (see [VideoPlayer.endsWhenCutOff]).
                val mayBeCut = created.value?.endsWhenCutOff == true && (playing?.source is PlaybackSource.Remote || state.audioTracks.isEmpty())
                cutShort = mayBeCut && endedShort(shown.positionMs, shown.durationMs)
                goOnAfterEnd()
            }
            PlayerStatus.Paused -> if (reporting) reportProgress(state, paused = true)
            // Played again after the end, or by itself after an error, which took the media controls away.
            PlayerStatus.Playing -> if (!reporting && !over) {
                playing?.let {
                    // The failure is over with it: its error would stay over the picture, and the controls would say "paused".
                    current.update { ui -> ui.copy(error = null) }
                    showInControls(it.item)
                }
                lookupRetried = false // it will end again
                beginReport(state.positionMs)
            }
            else -> Unit
        }
        if (state.status == PlayerStatus.Playing) {
            scheduleHide()
        } else if (!skipping || !state.status.isOnItsWay()) { // a skip leaves them as they are; the loading sign is there without them
            hideJob?.cancel()
            current.update { it.copy(controlsVisible = true) }
        }
    }

    /** Sets the sleep timer to [minutes] from now, replacing a running one; null cancels it. */
    fun setSleepTimer(minutes: Int?) {
        current.update { it.copy(sleepMinutes = minutes) }
        if (minutes == null) sleepTimer.cancel() else sleepTimer.start(minutes * sleepMinuteMs)
    }

    /**
     * The timer ran out: stop playback and send its stop report (waiting for it, with the media controls kept
     * meanwhile: the app may be in the background), then exit the app, or leave the player where it can't.
     * The same while the user is asked for the next episode; the question stays until the player is gone.
     * [late]: with nothing playing, the device may sleep or the system suspend the app, and the timer is noticed afterwards, which
     * may be because the user opened the app again. It doesn't quit in front of them: with the app on screen, or coming there in a
     * moment ([comesOnScreen]), only the player is left. Not on screen, nobody is there, and it exits as usual.
     */
    private suspend fun fallAsleep(late: Boolean) {
        over = true
        neighboursJob?.cancel()
        val inControls = controls != null
        stopKeepingControls()
        if (late && comesOnScreen()) return leave()
        awaitStopReport(inControls)
        if (late && onScreen()) return leave() // opened during that wait
        // Asks the screen to leave the player, which it does on its own time: exitApp follows at once, and the app's exit resets the back stack itself.
        current.update { it.copy(sleepExpired = true) }
        exitApp()
    }

    /** Whether the app is on screen now or in a moment: a suspended app that is opened may go on before its screen is started. */
    private suspend fun comesOnScreen(): Boolean {
        repeat((openingMs / OPENING_CHECK_MS).toInt()) {
            if (onScreen()) return true
            delay(OPENING_CHECK_MS)
        }
        return onScreen()
    }

    /**
     * Waits (bounded) for the stop report that [stopKeepingControls] made. [inControls]: the media controls were shown until then.
     * They wait for the report themselves, and are gone after it: on Android they are a service that the exit must not
     * find running. So do those that a failure took away a moment ago and that still wait for its report.
     */
    private suspend fun awaitStopReport(inControls: Boolean) {
        if (inControls || leaving != null) leavingJob?.join() else afterStop()
    }

    /** A key or button; [PlayerAction.Close] is the screen's to handle (it leaves the player). */
    fun onAction(action: PlayerAction) {
        if ((action == PlayerAction.PreviousEpisode || action == PlayerAction.NextEpisode) && standsStill()) sleepTimer.cancelOverdue()
        when (action) {
            PlayerAction.TogglePause -> togglePause()
            is PlayerAction.SeekBy -> seekBy(action.ms)
            is PlayerAction.VolumeBy -> volumeBy(action.delta)
            PlayerAction.ToggleMute -> {
                created.value?.setMuted(!current.value.player.muted)
                onUserActivity()
            }
            PlayerAction.ToggleFullscreen -> setFullscreen(!window.isFullscreen.value)
            PlayerAction.ExitFullscreen -> setFullscreen(false)
            PlayerAction.PreviousEpisode -> switchTo(current.value.previous)
            PlayerAction.NextEpisode -> switchTo(current.value.next)
            PlayerAction.SkipSegment -> skipSegment()
            PlayerAction.UndoSkip -> undoSkip()
            PlayerAction.Close -> close()
        }
    }

    /** The mouse moved or a key was pressed: show the controls, and hide them again 3 s later while playing. */
    fun onUserActivity() {
        if (levelSwiping) return
        current.update { it.copy(controlsVisible = true) }
        scheduleHide()
    }

    /** A hover or drag is on the seek bar: its preview and a drag in progress must not lose the controls, as the web's hovered bar keeps its own. */
    fun setSeekBarActive(active: Boolean) {
        seekBarActive = active
        if (active) {
            hideJob?.cancel()
            current.update { it.copy(controlsVisible = true) }
        } else {
            onUserActivity()
        }
    }

    /**
     * A swipe for the brightness or the volume is under way: the screen hides the controls meanwhile. Nothing the swipe does
     * shows them, and when it is over those that were shown get their full time again.
     */
    fun setLevelSwiping(active: Boolean) {
        levelSwiping = active
        if (active) hideJob?.cancel() else if (current.value.controlsVisible) onUserActivity()
    }

    fun setMenuOpen(open: Boolean) {
        menuOpen = open
        if (open) {
            hideJob?.cancel()
            current.update { it.copy(controlsVisible = true) }
        } else {
            onUserActivity()
        }
    }

    /**
     * Locks the screen's controls, or brings them back. The lock is only about the screen: the system's media controls go on
     * working. It stays on from episode to episode, until the user unlocks or leaves the player.
     */
    fun setLocked(locked: Boolean) {
        current.update { it.copy(locked = locked) }
        if (!locked) onUserActivity()
    }

    private fun setFullscreen(fullscreen: Boolean) {
        madeFullscreen = fullscreen
        window.setFullscreen(fullscreen)
    }

    private fun leaveFullscreenIfMine() {
        if (madeFullscreen && window.isFullscreen.value) setFullscreen(false)
    }

    /** What was playing is paused or over: the device may have slept since. */
    private fun standsStill() = current.value.player.status.let { it == PlayerStatus.Paused || it == PlayerStatus.Ended || it == PlayerStatus.Error }

    fun togglePause() {
        val player = created.value ?: return
        if (standsStill()) sleepTimer.cancelOverdue()
        endSkipping()
        when (current.value.player.status) {
            PlayerStatus.Playing, PlayerStatus.Buffering -> setPaused(player, true)
            PlayerStatus.Paused -> setPaused(player, false)
            PlayerStatus.Ended -> {
                seekInFile(0)
                setPaused(player, false)
            }
            else -> Unit
        }
    }

    fun seekBy(ms: Long) {
        onUserSeek((current.value.player.positionMs + ms).coerceAtLeast(0))
        if (skippedToEnd) {
            // From the end that is shown, not from where the player was left.
            if (ms < 0) seekTo((current.value.player.positionMs + ms).coerceAtLeast(0))
            return
        }
        val p = playing
        val target = reopenTargetMs
        if (reopenJob?.isActive == true && target != null) {
            seekInFile((target + ms).coerceIn(0, reopenLengthMs ?: Long.MAX_VALUE))
        } else if (p?.playMethod == PlayMethod.Transcode) {
            val now = latestPlayerState()
            seekInFile(((pendingSeek?.targetMs ?: now.positionMs) + ms).coerceIn(0, now.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE))
        } else {
            // Made after a seek that is still on its way, so it steps from that one's target.
            pendingSeek?.let { showSeek(it.fromMs, (it.targetMs + ms).coerceIn(0, current.value.player.durationMs.takeIf { d -> d > 0 } ?: Long.MAX_VALUE)) }
            created.value?.seekBy(ms)
        }
        onUserActivity()
    }

    fun seekTo(ms: Long) {
        onUserSeek(ms)
        seekInFile(ms)
        onUserActivity()
    }

    fun volumeBy(delta: Int) = setVolume(current.value.player.volume + delta)

    fun setVolume(percent: Int) {
        created.value?.setVolume(percent.coerceIn(0, 100))
        onUserActivity()
    }

    fun selectAudio(id: Int) {
        // A restart is on its way: the pick moves it (the player is stopped, and its position is not where the restart is going).
        val target = reopenTargetMs
        if (reopenJob?.isActive == true && target != null) {
            // The menu is the transcode's streams (ids are stream indexes) or, after a fallback from a direct play, still the player's tracks.
            val stream = if (current.value.audioChoices != null) id else audioMenu(current.value.streams, current.value.player.audioTracks).firstOrNull { it.id == id }?.streamIndex
            if (stream != null && stream != pendingChoice?.audioStreamIndex) reopen(PlaybackChoice(audioStreamIndex = stream, startPositionMs = target), target)
            return
        }
        val resolved = playing
        if (resolved != null && resolved.playMethod == PlayMethod.Transcode && current.value.audioChoices != null) {
            if (id == resolved.audioStreamIndex) return
            val at = positionToRestartAt()
            reopen(PlaybackChoice(audioStreamIndex = id, startPositionMs = at), at)
            return
        }
        defaults?.audioDone = true
        defaults?.audioCarried = false
        created.value?.selectAudio(id)
    }

    fun selectSubtitle(id: Int?) {
        if (id != null && id < 0) {
            // A transcode's embedded subtitle that isn't loaded: the stream restarts with it.
            val at = reopenTargetMs?.takeIf { reopenJob?.isActive == true } ?: positionToRestartAt()
            reopen(PlaybackChoice(subtitleStreamIndex = -id - 1, keepSubtitle = true, startPositionMs = at), at)
            return
        }
        defaults?.subtitleDone = true
        defaults?.subtitleCarried = false
        created.value?.selectSubtitle(id)
    }

    /** The user leaves the player: report the end, stop the sound at once, take the media controls away, and leave the fullscreen it entered. */
    fun close() {
        endReport(latestPlayerState(), ended = false)
        created.value?.stop()
        closeControls()
        leaveFullscreenIfMine()
    }

    override fun dispose() {
        endReport(latestPlayerState(), ended = false)
        closeControls()
        leaveFullscreenIfMine()
        super.dispose()
        // While a stop report is waited for (the end came in the background, say) the player is only stopped, and released
        // after it: on iOS a stopped player holds the time the app has in the background, and its release gives that back.
        val report = leavingJob
        if (report?.isActive == true) created.value?.stop() // something may have been started since: the sound doesn't wait for the report
        cleanup.launch(io) {
            val player = try {
                creation.await()
            } catch (_: Throwable) {
                null
            }
            report?.join()
            player?.release()
        }
    }

    private fun scheduleHide() {
        hideJob?.cancel()
        hideJob = scope.launch {
            delay(CONTROLS_TIMEOUT_MS)
            if (!menuOpen && !seekBarActive && !levelSwiping && current.value.player.status == PlayerStatus.Playing) current.update { it.copy(controlsVisible = false) }
        }
    }

    /**
     * There is no player, or nothing to play (at the start, or of the next episode or a restarted
     * stream): the error stays on screen until the user leaves or starts something else there. The
     * media controls go away meanwhile, once the last stop report is sent (see [takeControlsAway]).
     */
    private fun fail(message: String) {
        current.update { it.copy(error = message, controlsVisible = true) }
        takeControlsAway()
    }

    companion object {
        /** The stream index that says in a playback report that no subtitle is on, as upstream's clients do. */
        private const val SUBTITLES_OFF = -1

        const val UNSUPPORTED = "Playback isn't supported on this device yet."
        private const val PLAYBACK_FAILED = "Couldn't play this file."
        private const val CONTROLS_TIMEOUT_MS = 3_000L
        private const val PROGRESS_INTERVAL_MS = 10_000L

        /** How long after a late sleep timer the app may come on screen and stay open, and how often that is looked at. */
        internal const val OPENING_MS = 3_000L
        private const val OPENING_CHECK_MS = 100L

        /** How close before the end of a skipped segment the player may land without the button coming back. */
        private const val LANDING_MS = 3_000L

        /** How long a skip may take before the controls show that the player still loads. */
        private const val SKIPPING_MS = 10_000L

        /** How long it has to play after a skip before its buffering is its own again. */
        private const val SKIP_SETTLED_MS = 1_000L

        /** How long the screen says that something was skipped, and offers to undo it. */
        private const val JUST_SKIPPED_MS = 6_000L

        /** A burst of seeks (a held key) restarts a transcode once, after it ends. */
        private const val SEEK_DEBOUNCE_MS = 300L

        /** A position this close to a seek's target is the seek's: it may land on a keyframe nearby, and playback goes on from it. */
        private const val SEEK_ARRIVED_MS = 10_000L

        /** The bar doesn't wait for a seek shorter than this: positions come every 250 to 500 ms. */
        private const val SHORT_SEEK_MS = 1_000L

        /** How long a seek's target is shown when the player never gets there. */
        private const val SEEK_TIMEOUT_MS = 5_000L

        /** A seek this close to the end of what a transcode has sent restarts it there instead: the player would stop at the edge. */
        private const val TRANSCODE_EDGE_MS = 3_000L

        /** How long after the tracks are known the model waits for the preferred subtitle's external file before it stops looking. */
        private const val DEFAULTS_WAIT_MS = 10_000L
    }
}
