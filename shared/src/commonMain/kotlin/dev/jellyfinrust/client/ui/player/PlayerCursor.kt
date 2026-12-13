package dev.jellyfinrust.client.ui.player

import androidx.compose.ui.input.pointer.PointerIcon

/** The pointer over the player: hidden while the controls are, so it doesn't sit on the picture. */
fun playerPointerIcon(ui: PlayerUi): PointerIcon =
    if (!ui.controlsVisible && ui.error == null) hiddenPointerIcon() else PointerIcon.Default

/** An invisible pointer, where the platform has a mouse pointer to hide. */
internal expect fun hiddenPointerIcon(): PointerIcon
