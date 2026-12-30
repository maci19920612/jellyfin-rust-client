package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.jellyfinrust.client.api.ApiUrls
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.Session
import dev.jellyfinrust.client.ui.theme.AppIcons

val PosterWidth: Dp = 150.dp

private fun posterTarget(item: BaseItemDto): Pair<String, String?>? {
    val seriesPoster = item.seriesId?.let { id -> item.seriesPrimaryImageTag?.let { id to it } }
    return when {
        item.type == "Episode" && seriesPoster != null -> seriesPoster
        // A server may name the series without its poster's tag: ask for it untagged rather than
        // crop the episode's 16:9 still into a blurry 2:3 close-up.
        item.type == "Episode" && item.seriesId != null -> item.seriesId to null
        item.imageTags["Primary"] != null -> item.id to item.imageTags.getValue("Primary")
        seriesPoster != null -> seriesPoster
        // The server lists a tag only once it has an image row, and makes provider art on the first
        // request: ask untagged, as the web does.
        item.type in ARTWORK_TYPES -> item.id to null
        else -> null
    }
}

/**
 * A 2:3 poster URL resized by the server to [widthPx]. Episodes use their series' poster so rows
 * of posters stay uniform. A movie, series, season or video without a tag asks untagged (see below);
 * null for any other item without a poster.
 */
fun posterModel(session: Session, item: BaseItemDto, widthPx: Int): String? {
    val (id, tag) = posterTarget(item) ?: return null
    return ApiUrls.image(session.serverUrl, id, tag = tag, fillWidth = widthPx, fillHeight = widthPx * 3 / 2)
}

/** The item id whose saved download poster matches [posterModel]'s 2:3 image, or null if none applies. */
fun posterFallbackId(item: BaseItemDto): String? = posterTarget(item)?.first

/**
 * A 16:9 image for the web's landscape cards: an episode's own still, else the item's backdrop, else
 * its thumb, else its poster. An item with no tag at all asks for what the server may still make:
 * an episode's still, or a movie's or series' backdrop. Null for any other item with no image.
 */
fun landscapeModel(session: Session, item: BaseItemDto, widthPx: Int): String? {
    val (type, tag) = when {
        item.type == "Episode" && item.imageTags["Primary"] != null -> "Primary" to item.imageTags.getValue("Primary")
        item.backdropImageTags.isNotEmpty() -> "Backdrop" to item.backdropImageTags.first()
        item.imageTags["Thumb"] != null -> "Thumb" to item.imageTags.getValue("Thumb")
        item.imageTags["Primary"] != null -> "Primary" to item.imageTags.getValue("Primary")
        item.type == "Episode" -> "Primary" to null
        item.type in ARTWORK_TYPES -> "Backdrop" to null
        else -> return null
    }
    return ApiUrls.image(session.serverUrl, item.id, type = type, tag = tag, fillWidth = widthPx, fillHeight = widthPx * 9 / 16)
}

private fun libraryTarget(library: BaseItemDto, cover: BaseItemDto?): Pair<String, String?>? = when {
    library.imageTags["Primary"] != null -> library.id to library.imageTags.getValue("Primary")
    cover != null -> cover.id to cover.imageTags["Primary"]
    else -> null
}

/**
 * A library tile's 16:9 cover: the library's own image, else the poster of [cover], its newest item
 * (rust-impl never lists a library image; the web does the same). Null when there is neither.
 */
fun libraryModel(session: Session, library: BaseItemDto, cover: BaseItemDto?, widthPx: Int): String? {
    val (id, tag) = libraryTarget(library, cover) ?: return null
    return ApiUrls.image(session.serverUrl, id, tag = tag, fillWidth = widthPx, fillHeight = widthPx * 9 / 16)
}

/** The item id whose saved download poster matches [libraryModel], or null if none applies. */
fun libraryFallbackId(library: BaseItemDto, cover: BaseItemDto?): String? = libraryTarget(library, cover)?.first

/** A wide backdrop resized by the server; untagged for a movie or series without a tag, which the server may still make. */
fun backdropModel(session: Session, item: BaseItemDto, widthPx: Int): String? {
    val tag = item.backdropImageTags.firstOrNull() ?: if (item.type == "Movie" || item.type == "Series") null else return null
    return ApiUrls.image(session.serverUrl, item.id, type = "Backdrop", tag = tag, fillWidth = widthPx)
}

/** Items whose artwork the server may make when it is first asked for, so a missing tag is no proof of none. */
private val ARTWORK_TYPES = setOf("Movie", "Series", "Season", "Video")

/** A 16:9 episode thumbnail resized by the server, or null when it has none (an episode always asks: see the tag below). */
fun thumbModel(session: Session, item: BaseItemDto, widthPx: Int): String? {
    // Untagged for an episode of an older server, which lists no tag but makes the still when asked.
    val tag = item.imageTags["Primary"] ?: if (item.type == "Episode") null else return null
    return ApiUrls.image(session.serverUrl, item.id, tag = tag, fillWidth = widthPx, fillHeight = widthPx * 9 / 16)
}

/** How much of the item has been watched, or null when it hasn't been started (the web draws the bar only above 0.5 %). */
fun watchedFraction(item: BaseItemDto): Float? {
    val position = item.userData?.playbackPositionTicks ?: 0
    val runtime = item.runTimeTicks ?: 0
    return if (position > 0 && runtime > 0) (position.toFloat() / runtime).coerceIn(0f, 1f).takeIf { it > MIN_PROGRESS } else null
}

private const val MIN_PROGRESS = 0.005f

/** The poster width in pixels on this screen, for [posterModel]. */
@Composable
fun posterWidthPx(width: Dp = PosterWidth): Int = with(LocalDensity.current) { width.roundToPx() }

@Composable
fun Poster(model: Any?, title: String, modifier: Modifier = Modifier, aspect: Float = 2f / 3f) {
    Box(
        modifier.aspectRatio(aspect).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        // The initial shows until the image arrives, and stays if there is none or it fails.
        Text(title.take(1).uppercase(), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (model != null) {
            AsyncImage(model = model, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
fun PosterCard(
    title: String,
    subtitle: String?,
    imageModel: Any?,
    progress: Float?,
    downloaded: Boolean,
    /** The server marks it watched: a check in the corner, as the web's badge. */
    played: Boolean = false,
    width: Dp = PosterWidth,
    /** 2:3 for posters, 16:9 for the web's landscape cards (Continue Watching, Next Up). */
    aspect: Float = 2f / 3f,
    tag: String = "poster.$title",
    /** False for what can't be opened now (offline and not downloaded): greyed, and taps do nothing. */
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Column(
        Modifier.width(width).alpha(if (enabled) 1f else UnavailableAlpha).clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            // Read as the title with a downloaded state: the badge must not replace the card's name.
            .semantics { if (downloaded) stateDescription = "Downloaded" }
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally, // captions centred, as on the web
    ) {
        Box {
            Poster(imageModel, title, Modifier.fillMaxWidth(), aspect)
            if (downloaded || played) {
                Row(Modifier.align(Alignment.TopEnd).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (downloaded) CornerBadge(AppIcons.DownloadDone, "poster.downloaded")
                    if (played) CornerBadge(Icons.Filled.Check, "poster.played")
                }
            }
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).testTag("poster.progress"),
                )
            }
        }
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        if (subtitle != null) {
            Text(subtitle, maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A round accent badge with an icon, in the corner of a poster or still. */
@Composable
fun CornerBadge(icon: ImageVector, tag: String, modifier: Modifier = Modifier) {
    Icon(
        icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onPrimary,
        modifier = modifier.size(22.dp).background(MaterialTheme.colorScheme.primary, CircleShape).padding(3.dp).testTag(tag),
    )
}

/** Whether the server marks the item watched. */
fun isPlayed(item: BaseItemDto): Boolean = item.userData?.played == true

/** How faint something is drawn that can't be opened now. */
const val UnavailableAlpha = 0.35f

/** The line under a poster: the year, or the episode number. */
fun posterSubtitle(item: BaseItemDto): String? = when (item.type) {
    "Episode" -> listOfNotNull(
        item.parentIndexNumber?.let { "S$it" },
        item.indexNumber?.let { "E$it" },
    ).joinToString(":").ifEmpty { null }?.let { "${item.seriesName ?: ""} · $it".removePrefix(" · ") }
    else -> item.productionYear?.toString()
}
