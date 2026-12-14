package dev.jellyfinrust.client.ui.player

import coil3.request.ImageRequest
import coil3.request.allowRgb565

internal actual fun ImageRequest.Builder.cheapColors(): ImageRequest.Builder = allowRgb565(true)
