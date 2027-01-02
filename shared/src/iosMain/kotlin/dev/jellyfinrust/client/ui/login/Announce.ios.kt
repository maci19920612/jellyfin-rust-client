package dev.jellyfinrust.client.ui.login

// VoiceOver announces the live region; moving focus would flicker the keyboard.
internal actual val announceByRefocus: Boolean = false

// Compose compares the labels of the region with the same id, at most every 100 ms.
internal actual val liveRegionSpeaksItsLabel: Boolean = true
