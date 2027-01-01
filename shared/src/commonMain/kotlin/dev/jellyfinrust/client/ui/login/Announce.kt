package dev.jellyfinrust.client.ui.login

/**
 * True where screen readers ignore live regions (Compose Desktop's bridge never reads them): a
 * failed attempt on the field that already has focus then moves focus away and back, so it is heard.
 */
internal expect val announceByRefocus: Boolean

/**
 * True where a live region is announced by its own label, and only when that label changes (Compose on iOS): the region
 * then merges its message, and each failed attempt gets a region of its own, so that the same words are heard again.
 */
internal expect val liveRegionSpeaksItsLabel: Boolean
