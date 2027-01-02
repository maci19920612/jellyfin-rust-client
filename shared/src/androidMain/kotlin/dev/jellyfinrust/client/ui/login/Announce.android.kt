package dev.jellyfinrust.client.ui.login

// TalkBack announces the live region; moving focus would flicker the keyboard.
internal actual val announceByRefocus: Boolean = false

// TalkBack is told of any change inside the region and reads what is in it.
internal actual val liveRegionSpeaksItsLabel: Boolean = false
