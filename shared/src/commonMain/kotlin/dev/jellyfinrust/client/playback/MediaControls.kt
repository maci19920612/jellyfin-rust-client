package dev.jellyfinrust.client.playback

import dev.jellyfinrust.client.api.ApiUrls
import dev.jellyfinrust.client.api.BaseItemDto
import kotlin.math.abs

/**
 * The system's own controls for what plays: the media notification and lock screen, and the
 * buttons of a headset. The player shows them its state and takes their commands, so playback can
 * be followed and steered while the app is not on screen.
 */
interface MediaControls {
    /**
     * Starts showing a playback. [onCommand] is called on the main thread with what the user asks
     * for there. Only one playback is shown at a time: a new one takes the place of the last.
     */
    fun open(onCommand: (RemoteCommand) -> Unit): Session

    interface Session {
        /** What plays now; call it on the main thread. */
        fun update(now: NowPlaying)

        /** Playback is over: the controls go away. Nothing is shown or asked for after it. */
        fun close()
    }
}

/** Where the system has no such controls (desktop), or in tests. */
object NoMediaControls : MediaControls {
    override fun open(onCommand: (RemoteCommand) -> Unit): MediaControls.Session = object : MediaControls.Session {
        override fun update(now: NowPlaying) = Unit
        override fun close() = Unit
    }
}

enum class NowPlayingStatus {
    Playing,

    /** It will play by itself: buffering, a stream being started, the next episode on its way. */
    Loading,
    Paused,

    /** It played to its end and nothing follows: it waits for the user as a pause does, but with nothing left to play on from. */
    Ended,
}

/** A picture's encoded bytes (a JPEG or PNG as the server sent it). Two are equal only when they are the same object. */
class Artwork(val bytes: ByteArray)

/** What the system's media controls show. */
data class NowPlaying(
    val title: String,
    /** The second line: an episode's series; null for a film. */
    val subtitle: String?,
    val artwork: Artwork?,
    val status: NowPlayingStatus,
    /** Where playback is in the file; while [NowPlayingStatus.Playing] it runs on from here by itself. */
    val positionMs: Long,
    /** 0 when not known. */
    val durationMs: Long,
    val hasPrevious: Boolean,
    val hasNext: Boolean,
)

/** What the user asks for in the system's media controls. */
sealed interface RemoteCommand {
    data object Play : RemoteCommand
    data object Pause : RemoteCommand
    data object TogglePause : RemoteCommand
    data class SeekBy(val ms: Long) : RemoteCommand

    /** To a position in the file. */
    data class SeekTo(val ms: Long) : RemoteCommand
    data object Next : RemoteCommand
    data object Previous : RemoteCommand

    /** End playback and leave the player (the app was removed from the recent apps). */
    data object Stop : RemoteCommand
}

/**
 * Android's media session sees the playing item in a playlist, between stand-ins for the episode
 * before and after it (those that exist), so that the system offers its previous and next buttons.
 * The place of the playing item in it.
 */
fun sessionItemIndex(now: NowPlaying?): Int = if (now?.hasPrevious == true) 1 else 0

/** What a seek of the media session asks for: another entry of that playlist is the episode before or after; [positionMs] is null for "the start". */
fun sessionSeekCommand(now: NowPlaying?, itemIndex: Int, positionMs: Long?): RemoteCommand {
    val current = sessionItemIndex(now)
    return when {
        itemIndex > current -> RemoteCommand.Next
        itemIndex < current -> RemoteCommand.Previous
        else -> RemoteCommand.SeekTo((positionMs ?: 0).coerceAtLeast(0))
    }
}

/** How Android's playback service, which keeps the app playing in the background, is started. */
enum class ServiceStart {
    /** Not at all. */
    None,

    /** As any service: Android lets an app that is on screen (or was a moment ago) do that. */
    Plain,

    /** As a foreground service, the one kind an app in the background may start; it then has seconds to show its notification. */
    Foreground,
}

/**
 * How to start the playback service for a playback in [status]. [running]: one runs already.
 * [refused]: Android refused a plain start just now, which it does to an app in the background.
 *
 * Only what plays, or is about to, needs the service. What waits for the user gets by without:
 * Android ends the service of an app that sits in the background not playing, and the user is in
 * the app, or presses play in the system's controls, when it plays again.
 */
fun playbackServiceStart(status: NowPlayingStatus, running: Boolean, refused: Boolean): ServiceStart = when {
    running -> ServiceStart.None
    status != NowPlayingStatus.Playing && status != NowPlayingStatus.Loading -> ServiceStart.None
    refused -> ServiceStart.Foreground
    else -> ServiceStart.Plain
}

/**
 * How long Android's playback service stays in the foreground (where Android keeps the app alive)
 * after the playback stopped playing in [status]. A paused one stays for [pausedMs], so that it
 * plays on from the notification or a headset; one that has ended has nothing to play on, and
 * leaves at once. Its notification stays, and can be swiped away.
 */
fun foregroundLingerMs(status: NowPlayingStatus, pausedMs: Long): Long = if (status == NowPlayingStatus.Ended) 0 else pausedMs

/**
 * Whether the media controls, which were last shown [shown] [elapsedMs] ago, must be shown [next].
 * They count a playing position on by themselves, so a position is news only when it is somewhere
 * else than they think (a seek, a stall): the player's twice-a-second positions are not.
 */
fun mediaControlsOutdated(shown: NowPlaying?, elapsedMs: Long, next: NowPlaying): Boolean {
    if (shown == null) return true
    if (shown.copy(positionMs = 0) != next.copy(positionMs = 0)) return true
    val expected = shown.positionMs + if (shown.status == NowPlayingStatus.Playing) elapsedMs else 0
    return abs(next.positionMs - expected) > POSITION_DRIFT_MS
}

private const val POSITION_DRIFT_MS = 1_500L

/** The picture the media controls show for [item], [widthPx] wide: its own, else its series' poster; null when it has none. */
fun artworkUrl(serverUrl: String, item: BaseItemDto, widthPx: Int = ARTWORK_WIDTH_PX): String? {
    val own = item.imageTags["Primary"]
    val seriesId = item.seriesId
    return when {
        own != null -> ApiUrls.image(serverUrl, item.id, tag = own, fillWidth = widthPx)
        seriesId != null && item.seriesPrimaryImageTag != null -> ApiUrls.image(serverUrl, seriesId, tag = item.seriesPrimaryImageTag, fillWidth = widthPx)
        else -> null
    }
}

/** Enough for a notification and a lock screen; a small download. */
private const val ARTWORK_WIDTH_PX = 480

/** A picture larger than this is not shown: it is held in memory while the item plays. */
const val ARTWORK_MAX_BYTES = 512 * 1024
