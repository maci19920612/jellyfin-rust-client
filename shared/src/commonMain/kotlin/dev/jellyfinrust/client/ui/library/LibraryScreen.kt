package dev.jellyfinrust.client.ui.library

import dev.jellyfinrust.client.ui.components.withoutTop
import dev.jellyfinrust.client.ui.components.plus
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.ui.platform.LocalLayoutDirection
import dev.jellyfinrust.client.ui.components.LocalContentInsets
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.ui.components.EmptyView
import dev.jellyfinrust.client.ui.components.ErrorView
import dev.jellyfinrust.client.ui.components.PosterCard
import dev.jellyfinrust.client.ui.components.PosterWidth
import dev.jellyfinrust.client.ui.components.PullRefresh
import dev.jellyfinrust.client.ui.components.isPlayed
import dev.jellyfinrust.client.ui.components.posterSubtitle
import dev.jellyfinrust.client.ui.components.watchedFraction
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull

@Composable
fun LibraryScreen(
    name: String,
    model: LibraryModel,
    posterModel: (BaseItemDto) -> Any?,
    onOpen: (BaseItemDto) -> Unit,
    downloaded: (BaseItemDto) -> Boolean = { false },
    available: (BaseItemDto) -> Boolean = { true },
) {
    val state by model.state.collectAsState()
    val refreshing by model.refreshing.collectAsState()
    LaunchedEffect(model) { model.onShown() }
    PullRefresh(refreshing, model::refresh) {
        LibraryContent(name, state, model.gridState, posterModel, onOpen, model::loadMoreIfNeeded, model::retry, downloaded, available)
    }
}

@Composable
fun LibraryContent(
    name: String,
    state: LibraryState,
    gridState: LazyGridState,
    posterModel: (BaseItemDto) -> Any?,
    onOpen: (BaseItemDto) -> Unit,
    onNearEnd: (lastVisibleIndex: Int) -> Unit,
    onRetry: () -> Unit,
    downloaded: (BaseItemDto) -> Boolean = { false },
    /** Whether an item can be opened now; the rest are greyed (offline, not downloaded). */
    available: (BaseItemDto) -> Boolean = { true },
) {
    when {
        state.available.isNotEmpty() -> Unit // something to show, whatever became of the pages
        state.items.isEmpty() && state.error != null -> return Swipeable { ErrorView(state.error, onRetry) }
        state.items.isEmpty() && state.endReached -> return Swipeable { EmptyView("This library is empty") }
        state.items.isEmpty() -> return Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
    val groups = remember(state.items, state.available) { state.groups() }
    // A grid at its start stays there when a refresh puts something new first; it would come in out of sight, above the first row.
    // With groups shown, a heading is first and stays.
    remember(groups.rest.firstOrNull()?.id) {
        Snapshot.withoutReadObservation { if (gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0) gridState.requestScrollToItem(0) }
    }
    // In an effect, which runs before the grid is laid out with the new groups.
    DisposableEffect(gridState, groups.available) {
        gridState.keepPlace(groups)
        onDispose {}
    }
    val nearEnd by rememberUpdatedState(onNearEnd)
    val cellCount by rememberUpdatedState(groups.size)
    val notLoaded by rememberUpdatedState(groups.size - state.items.size) // headings, and available items of later pages
    LaunchedEffect(gridState) {
        // Keyed on the counts too: a page can land without moving the last visible index, and one of only
        // available items, which are listed already, without adding a cell.
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { Triple(it, cellCount, notLoaded) } }
            .filterNotNull()
            .distinctUntilChanged()
            .collect { (lastVisible, _, extra) -> nearEnd(lastVisible - extra) }
    }
    val insets = LocalContentInsets.current
    val direction = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().testTag("screen.library")) {
        Box(Modifier.fillMaxWidth()) {
            // Dragging the title moves the grid, so a swipe down that starts there refreshes as well. Behind the
            // text and without semantics: for a screen reader only the grid scrolls.
            Box(Modifier.matchParentSize().clearAndSetSemantics {}.scrollable(gridState, Orientation.Vertical, reverseDirection = true))
            Text(name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 24.dp + insets.calculateStartPadding(direction), end = insets.calculateEndPadding(direction), top = 24.dp + insets.calculateTopPadding(), bottom = 8.dp))
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(PosterWidth),
            state = gridState,
            contentPadding = insets.withoutTop() + PaddingValues(24.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.fillMaxSize().testTag("library.grid"),
        ) {
            fun posters(items: List<BaseItemDto>, cell: LibraryCell) = items(items, key = { it.id }, contentType = { cell }) { item ->
                PosterCard(item.name, posterSubtitle(item), posterModel(item), watchedFraction(item), downloaded = downloaded(item), played = isPlayed(item), enabled = available(item)) { onOpen(item) }
            }
            if (groups.available.isNotEmpty()) {
                heading("Available offline", "library.available")
                posters(groups.available, LibraryCell.Available)
                if (groups.rest.isNotEmpty()) heading("Not downloaded", "library.unavailable")
            }
            posters(groups.rest, LibraryCell.Rest)
            if (state.loadingMore || state.error != null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        if (state.error != null) {
                            OutlinedButton(onClick = onRetry) { Text("Retry") }
                        } else {
                            CircularProgressIndicator()
                        }
                    }
                }
            }
        }
    }
}

/** What stands in for the grid, in a list, so it can be swiped down too (see [PullRefresh]). */
@Composable
private fun Swipeable(content: @Composable () -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item { Box(Modifier.fillParentMaxSize()) { content() } }
    }
}

/** A group's heading, across the grid. Its key, the test tag, can't be an item's id. */
private fun LazyGridScope.heading(text: String, tag: String) = item(key = tag, span = { GridItemSpan(maxLineSpan) }, contentType = LibraryCell.Heading) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() }.testTag(tag))
}
