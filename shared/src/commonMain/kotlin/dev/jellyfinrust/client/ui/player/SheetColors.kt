package dev.jellyfinrust.client.ui.player

import coil3.request.ImageRequest

/** Lets Android decode a picture at 2 bytes a pixel instead of 4 (frames of a video lose nothing the eye sees); no-op elsewhere. */
internal expect fun ImageRequest.Builder.cheapColors(): ImageRequest.Builder
