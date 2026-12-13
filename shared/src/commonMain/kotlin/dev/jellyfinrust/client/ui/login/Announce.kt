package dev.jellyfinrust.client.ui.login

/**
 * True where screen readers ignore live regions (Compose Desktop's bridge never reads them): a
 * failed attempt on the field that already has focus then moves focus away and back, so it is heard.
 */
internal expect val announceByRefocus: Boolean
