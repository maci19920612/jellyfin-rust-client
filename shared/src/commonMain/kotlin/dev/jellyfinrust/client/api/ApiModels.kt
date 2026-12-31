package dev.jellyfinrust.client.api

import dev.jellyfinrust.client.BuildInfo
import dev.jellyfinrust.client.playback.DeviceProfile
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** JSON settings for the Jellyfin API: tolerant of fields this client doesn't know. */
val ApiJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
    encodeDefaults = true
}

@Serializable
data class BaseItemDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String = "",
    @SerialName("Type") val type: String = "",
    @SerialName("ServerId") val serverId: String? = null,
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("SeasonId") val seasonId: String? = null,
    @SerialName("SeasonName") val seasonName: String? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("OfficialRating") val officialRating: String? = null,
    @SerialName("CommunityRating") val communityRating: Double? = null,
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String> = emptyMap(),
    @SerialName("BackdropImageTags") val backdropImageTags: List<String> = emptyList(),
    @SerialName("SeriesPrimaryImageTag") val seriesPrimaryImageTag: String? = null,
    @SerialName("UserData") val userData: UserItemDataDto? = null,
    @SerialName("MediaSources") val mediaSources: List<MediaSourceInfo>? = null,
    /** `Virtual` for an episode without a file (missing, or announced and not out yet). */
    @SerialName("LocationType") val locationType: String? = null,
    /** The seek bar's preview sheets, `{mediaSourceId: {width: info}}`; only a single item's answer has them. */
    @SerialName("Trickplay") val trickplay: Map<String, Map<String, TrickplayInfoDto>>? = null,
)

/** One width of an item's trickplay sheets. */
@Serializable
data class TrickplayInfoDto(
    @SerialName("Width") val width: Int = 0,
    @SerialName("Height") val height: Int = 0,
    @SerialName("TileWidth") val tileWidth: Int = 0,
    @SerialName("TileHeight") val tileHeight: Int = 0,
    @SerialName("ThumbnailCount") val thumbnailCount: Int = 0,
    /** Milliseconds between two frames. */
    @SerialName("Interval") val interval: Int = 0,
    @SerialName("Bandwidth") val bandwidth: Int = 0,
)

/**
 * Whether there is a file to download: missing and announced (Virtual) items have none, and an item
 * without a media source has nothing to fetch. The download queue and the buttons' counts share it.
 */
val BaseItemDto.isDownloadable: Boolean get() = !mediaSources.isNullOrEmpty() && locationType != "Virtual"

@Serializable
data class UserItemDataDto(
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long = 0,
    @SerialName("Played") val played: Boolean = false,
    @SerialName("LastPlayedDate") val lastPlayedDate: String? = null,
)

@Serializable
data class MediaSourceInfo(
    @SerialName("Id") val id: String,
    @SerialName("Container") val container: String? = null,
    @SerialName("Size") val size: Long? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("MediaStreams") val mediaStreams: List<MediaStream> = emptyList(),
)

@Serializable
data class MediaStream(
    @SerialName("Index") val index: Int,
    @SerialName("Type") val type: String = "",
    @SerialName("Codec") val codec: String? = null,
    @SerialName("Language") val language: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("DisplayTitle") val displayTitle: String? = null,
    @SerialName("IsExternal") val isExternal: Boolean = false,
    @SerialName("IsDefault") val isDefault: Boolean = false,
    @SerialName("IsForced") val isForced: Boolean = false,
    @SerialName("Channels") val channels: Int? = null,
    /** A video stream's picture size in pixels; null for other streams or a server that doesn't say. */
    @SerialName("Width") val width: Int? = null,
    @SerialName("Height") val height: Int? = null,
    /** Degrees a video is turned for display (upstream; the stored [width] and [height] are before it). rust-impl sends none. */
    @SerialName("Rotation") val rotation: Int? = null,
    /** How a PlaybackInfo answer says a subtitle reaches the player (`External`, `Embed`...); upstream Jellyfin names its file in [deliveryUrl]. */
    @SerialName("DeliveryMethod") val deliveryMethod: String? = null,
    @SerialName("DeliveryUrl") val deliveryUrl: String? = null,
)

@Serializable
data class ItemsResult(
    @SerialName("Items") val items: List<BaseItemDto> = emptyList(),
    /** Null when the server leaves it out; paging then stops at a short page. */
    @SerialName("TotalRecordCount") val totalRecordCount: Int? = null,
    @SerialName("StartIndex") val startIndex: Int = 0,
)

@Serializable
data class UserDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String = "",
)

@Serializable
data class AuthenticationResult(
    @SerialName("User") val user: UserDto,
    @SerialName("AccessToken") val accessToken: String,
    @SerialName("ServerId") val serverId: String = "",
)

@Serializable
data class PublicSystemInfo(
    @SerialName("Id") val id: String,
    @SerialName("ServerName") val serverName: String? = null,
    @SerialName("Version") val version: String? = null,
)

/** Authenticated `GET /System/Info` fields; build metadata is absent on older servers. */
@Serializable
data class SystemInfo(
    @SerialName("Id") val id: String = "",
    @SerialName("ServerName") val serverName: String? = null,
    @SerialName("Version") val version: String? = null,
    @SerialName("BuildCommit") val buildCommit: String? = null,
    @SerialName("BuildDirty") val buildDirty: Boolean = false,
) {
    /** Formatted version and commit when the server reports [buildCommit]; null otherwise. */
    fun formattedBuild(): String? {
        val hash = buildCommit?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val commit = BuildInfo(hash, buildDirty).commitLabel()
        val ver = version?.trim()?.takeIf { it.isNotEmpty() }
        return if (ver != null) "$ver ($commit)" else commit
    }
}

/** A server found at [baseUrl], after redirects. */
data class ResolvedServer(val baseUrl: String, val info: PublicSystemInfo)

@Serializable
data class PlaybackReport(
    @SerialName("ItemId") val itemId: String,
    @SerialName("MediaSourceId") val mediaSourceId: String? = null,
    @SerialName("PositionTicks") val positionTicks: Long = 0,
    @SerialName("IsPaused") val isPaused: Boolean = false,
    @SerialName("PlaySessionId") val playSessionId: String? = null,
    @SerialName("PlayMethod") val playMethod: String = "DirectPlay",
    /** The tracks in use, as the server's stream indexes; left out when not known. A subtitle of -1 is off. */
    @SerialName("AudioStreamIndex") val audioStreamIndex: Int? = null,
    @SerialName("SubtitleStreamIndex") val subtitleStreamIndex: Int? = null,
)

/** A signed-in device, and what it plays. A server that doesn't keep that leaves the last three out. */
@Serializable
data class SessionInfoDto(
    @SerialName("Id") val id: String = "",
    @SerialName("UserId") val userId: String = "",
    @SerialName("DeviceId") val deviceId: String = "",
    @SerialName("DeviceName") val deviceName: String = "",
    @SerialName("NowPlayingItem") val nowPlayingItem: BaseItemDto? = null,
    @SerialName("PlayState") val playState: PlayStateDto? = null,
    @SerialName("LastPlaybackCheckIn") val lastPlaybackCheckIn: String? = null,
    /** Whether the session takes commands now. rust-impl says both by whether its WebSocket is open; null: the server doesn't say. */
    @SerialName("SupportsRemoteControl") val supportsRemoteControl: Boolean? = null,
    @SerialName("SupportsMediaControl") val supportsMediaControl: Boolean? = null,
)

/** How a session plays its item, from its last playback report. */
@Serializable
data class PlayStateDto(
    @SerialName("PositionTicks") val positionTicks: Long? = null,
    @SerialName("IsPaused") val isPaused: Boolean = false,
    @SerialName("AudioStreamIndex") val audioStreamIndex: Int? = null,
    @SerialName("SubtitleStreamIndex") val subtitleStreamIndex: Int? = null,
    @SerialName("MediaSourceId") val mediaSourceId: String? = null,
)

/**
 * The body of `POST /Items/{id}/PlaybackInfo`. Null fields are left out, so the server takes its
 * defaults: a server that doesn't know the profile or a flag doesn't see it.
 */
@Serializable
data class PlaybackInfoRequest(
    @SerialName("DeviceProfile") val deviceProfile: DeviceProfile? = null,
    @SerialName("MaxStreamingBitrate") val maxStreamingBitrate: Long? = null,
    @SerialName("StartTimeTicks") val startTimeTicks: Long? = null,
    @SerialName("AudioStreamIndex") val audioStreamIndex: Int? = null,
    @SerialName("MediaSourceId") val mediaSourceId: String? = null,
    @SerialName("EnableDirectPlay") val enableDirectPlay: Boolean? = null,
    @SerialName("EnableDirectStream") val enableDirectStream: Boolean? = null,
    @SerialName("AllowVideoStreamCopy") val allowVideoStreamCopy: Boolean? = null,
    @SerialName("AllowAudioStreamCopy") val allowAudioStreamCopy: Boolean? = null,
    @SerialName("IsPlayback") val isPlayback: Boolean = true,
    @SerialName("AutoOpenLiveStream") val autoOpenLiveStream: Boolean = false,
)

@Serializable
data class PlaybackInfoResponse(
    @SerialName("MediaSources") val mediaSources: List<PlaybackMediaSource> = emptyList(),
    @SerialName("PlaySessionId") val playSessionId: String? = null,
)

/** A media source as PlaybackInfo describes it: what the client may do with it, and where. The URLs are the server's, usually relative. */
@Serializable
data class PlaybackMediaSource(
    @SerialName("Id") val id: String,
    @SerialName("Container") val container: String? = null,
    /** Null when the server doesn't say (one that predates the profile): the flags are then unknown. */
    @SerialName("SupportsDirectPlay") val supportsDirectPlay: Boolean? = null,
    @SerialName("SupportsDirectStream") val supportsDirectStream: Boolean? = null,
    @SerialName("SupportsTranscoding") val supportsTranscoding: Boolean? = null,
    @SerialName("DirectStreamUrl") val directStreamUrl: String? = null,
    @SerialName("TranscodingUrl") val transcodingUrl: String? = null,
    @SerialName("TranscodingSubProtocol") val transcodingSubProtocol: String? = null,
    @SerialName("TranscodingContainer") val transcodingContainer: String? = null,
    @SerialName("MediaStreams") val mediaStreams: List<MediaStream> = emptyList(),
)

@Serializable
internal data class AuthenticateRequest(
    @SerialName("Username") val username: String,
    @SerialName("Pw") val pw: String,
)

/** The `Fields` each screen asks for, and nothing more. */
object Fields {
    val GRID = listOf("ProductionYear")
    val DETAILS = listOf("Overview", "MediaSources", "Genres", "OfficialRating", "CommunityRating", "ProductionYear")
}

/** A successful sign-in and the base URL it answered under (after any redirect). */
data class Authenticated(val result: AuthenticationResult, val baseUrl: String)

/** The web client's display preferences; only the free-form settings it keeps there matter here. */
@Serializable
data class DisplayPreferencesDto(
    @SerialName("CustomPrefs") val customPrefs: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
)
