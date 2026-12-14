package dev.jellyfinrust.client.ui.player

import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.allowRgb565

internal actual fun ImageRequest.Builder.cheapColors(): ImageRequest.Builder =
    // Hardware bitmaps (Coil's default from API 26) stay 8888, so they are off for the sheets.
    allowHardware(false).allowRgb565(true)
