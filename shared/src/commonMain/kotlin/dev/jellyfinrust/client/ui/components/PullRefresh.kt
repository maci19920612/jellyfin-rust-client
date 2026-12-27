package dev.jellyfinrust.client.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag

/**
 * Refreshes [content], something that scrolls, when it is swiped down at its top. Only a finger or
 * a stylus does: a mouse wheel, Page Up and an accessibility service scroll in the same way, but
 * have no release that would take the pulled indicator away again.
 * It works through nested scrolling, so it doesn't need the platform's overscroll effect.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PullRefresh(refreshing: Boolean, onRefresh: () -> Unit, content: @Composable () -> Unit) {
    val state = rememberPullToRefreshState()
    val touchOnly = remember { TouchOnly() }
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        state = state,
        modifier = Modifier.fillMaxSize().pointerInput(touchOnly) {
            awaitPointerEventScope {
                var released = false
                while (true) {
                    // The last moves of a finger are handled a moment after it is lifted.
                    val event = if (released) withTimeoutOrNull(LAST_MOVES_MS) { awaitPointerEvent(PointerEventPass.Initial) } else awaitPointerEvent(PointerEventPass.Initial)
                    val touches = event?.changes?.filter { it.type == PointerType.Touch || it.type == PointerType.Stylus }.orEmpty()
                    touchOnly.touched = touches.isNotEmpty()
                    released = touches.isNotEmpty() && touches.none { it.pressed }
                }
            }
        },
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = state,
                isRefreshing = refreshing,
                // Below the status bar where no bar of the app's own is above the content.
                modifier = Modifier.align(Alignment.TopCenter).padding(top = LocalContentInsets.current.calculateTopPadding())
                    .testTag(if (refreshing) "refresh.running" else "refresh.idle"),
            )
        },
    ) {
        Box(Modifier.fillMaxSize().nestedScroll(touchOnly)) { content() }
    }
}

private const val LAST_MOVES_MS = 200L

/**
 * Between the content and the pull: takes what is left of a scroll at the top unless it comes from
 * touch, so the pull never sees it. Only what the pull would react to: a fling must learn that it
 * has reached the end, or it runs on and takes the next tap.
 */
private class TouchOnly : NestedScrollConnection {
    var touched = false

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (touched || source != NestedScrollSource.UserInput || available.y <= 0f) Offset.Zero else Offset(0f, available.y)
}
