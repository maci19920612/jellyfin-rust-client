package dev.jellyfinrust.client.ui.images

import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.ImageRequest

/** How often the server has come back since the app started; see [ServerImage]. */
val LocalReconnects = staticCompositionLocalOf<IntState> { mutableIntStateOf(0) }

/**
 * An image from the server, filling [modifier]'s box. One that failed, or that only the poster saved
 * with a download stands in for, is asked for again when the server is back ([LocalReconnects]); one
 * that arrived is left alone. [model] is a URL or a [FallbackImage]; anything else is a local file,
 * which loads as it is.
 */
@Composable
fun ServerImage(
    model: Any,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    colorFilter: ColorFilter? = null,
) {
    // The attempt that brought the server's own image. Once there is one, reconnects are no longer read.
    var arrivedAt by remember(model) { mutableStateOf<Int?>(null) }
    val attempt = arrivedAt ?: LocalReconnects.current.intValue
    val standIn = remember(model) { StandIn() }
    val context = LocalPlatformContext.current
    val request = remember(context, model, attempt) {
        ImageRequest.Builder(context)
            .data(
                when (model) {
                    is FallbackImage -> model.copy(attempt = attempt)
                    is String -> FallbackImage(model, fallbackItemId = null, attempt)
                    else -> model
                },
            )
            .placeholderMemoryCacheKey(standIn.key) // the saved poster stays until the server's image is there
            .build()
    }
    AsyncImage(
        request, contentDescription, modifier,
        onSuccess = { if (isSavedPoster(it.result)) standIn.key = it.result.memoryCacheKey else arrivedAt = attempt },
        contentScale = ContentScale.Crop,
        colorFilter = colorFilter,
    )
}

/** Where the saved poster on screen is in the memory cache. No state: only the next attempt reads it. */
private class StandIn(var key: MemoryCache.Key? = null)
