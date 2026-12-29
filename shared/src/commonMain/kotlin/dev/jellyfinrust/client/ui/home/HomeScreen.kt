package dev.jellyfinrust.client.ui.home

import dev.jellyfinrust.client.ui.components.contentPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import coil3.compose.AsyncImage
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.HomeData
import dev.jellyfinrust.client.ui.components.EmptyView
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.components.LoadableContent
import dev.jellyfinrust.client.ui.components.PosterCard
import dev.jellyfinrust.client.ui.components.PullRefresh
import dev.jellyfinrust.client.ui.components.isPlayed
import dev.jellyfinrust.client.ui.components.posterSubtitle
import dev.jellyfinrust.client.ui.components.watchedFraction

@Composable
fun HomeScreen(
    model: HomeModel,
    posterModel: (BaseItemDto) -> Any?,
    onOpen: (BaseItemDto) -> Unit,
    downloaded: (BaseItemDto) -> Boolean = { false },
    landscapeModel: (BaseItemDto) -> Any? = { null },
    libraryModel: (library: BaseItemDto, cover: BaseItemDto?) -> Any? = { _, _ -> null },
    onOpenLibrary: (BaseItemDto) -> Unit = {},
    available: (BaseItemDto) -> Boolean = { true },
) {
    val state by model.state.collectAsState()
    val refreshing by model.refreshing.collectAsState()
    LaunchedEffect(model) { model.onShown() }
    PullRefresh(refreshing, model::refresh) {
        HomeContent(state, posterModel, onOpen, model::reload, downloaded, landscapeModel, libraryModel, onOpenLibrary, available)
    }
}

@Composable
fun HomeContent(
    state: Loadable<HomeData>,
    posterModel: (BaseItemDto) -> Any?,
    onOpen: (BaseItemDto) -> Unit,
    onRetry: () -> Unit,
    downloaded: (BaseItemDto) -> Boolean = { false },
    landscapeModel: (BaseItemDto) -> Any? = { null },
    libraryModel: (library: BaseItemDto, cover: BaseItemDto?) -> Any? = { _, _ -> null },
    onOpenLibrary: (BaseItemDto) -> Unit = {},
    /** Whether an item can be opened now; the rest are greyed (offline, not downloaded). Libraries always open. */
    available: (BaseItemDto) -> Boolean = { true },
) {
    Box(Modifier.fillMaxSize().testTag("screen.home")) {
        LoadableContent(state, onRetry) { data ->
            if (data.resume.isEmpty() && data.latest.isEmpty() && data.nextUp.isEmpty()) {
                // In a list, so it can be swiped down to look again.
                LazyColumn(Modifier.fillMaxSize()) {
                    item { Box(Modifier.fillParentMaxSize()) { EmptyView("Nothing here yet. Add media to a library on the server.") } }
                }
                return@LoadableContent
            }
            // The web home's sections, in its order.
            LazyColumn(
                Modifier.fillMaxSize().testTag("home.list"),
                contentPadding = contentPadding(PaddingValues(vertical = 24.dp)),
                verticalArrangement = Arrangement.spacedBy(30.dp),
            ) {
                if (data.libraries.isNotEmpty()) {
                    item(key = "media") {
                        Section("My Media", data.libraries) {
                            items(data.libraries, key = { it.id }) { library -> LibraryTile(library, libraryModel(library, data.latest.firstOrNull { it.library.id == library.id }?.items?.firstOrNull())) { onOpenLibrary(library) } }
                        }
                    }
                }
                if (data.resume.isNotEmpty()) {
                    item(key = "resume") { LandscapeRow("Continue Watching", data.resume, landscapeModel, onOpen, downloaded, available) }
                }
                if (data.nextUp.isNotEmpty()) {
                    item(key = "nextUp") { LandscapeRow("Next Up", data.nextUp, landscapeModel, onOpen, downloaded, available) }
                }
                items(data.latest, key = { "latest-${it.library.id}" }) { row ->
                    Section("Recently Added in ${row.library.name}", row.items) {
                        items(row.items, key = { it.id }) { item ->
                            PosterCard(
                                title = item.name,
                                subtitle = posterSubtitle(item),
                                imageModel = posterModel(item),
                                progress = watchedFraction(item),
                                downloaded = downloaded(item),
                                played = isPlayed(item),
                                enabled = available(item),
                            ) { onOpen(item) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, items: List<BaseItemDto>, content: LazyListScope.() -> Unit) {
    val row = rememberLazyListState()
    // A row at its start stays there when a refresh puts something new first; it would come in out of sight, before the first card.
    remember(items.firstOrNull()?.id) {
        Snapshot.withoutReadObservation { if (row.firstVisibleItemIndex == 0 && row.firstVisibleItemScrollOffset == 0) row.requestScrollToItem(0) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp))
        LazyRow(state = row, contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), content = content)
    }
}

/** 16:9 cards captioned as the web does: the series, then "S1E3 - Name"; a movie by its name and year. */
@Composable
private fun LandscapeRow(
    title: String,
    items: List<BaseItemDto>,
    landscapeModel: (BaseItemDto) -> Any?,
    onOpen: (BaseItemDto) -> Unit,
    downloaded: (BaseItemDto) -> Boolean,
    available: (BaseItemDto) -> Boolean,
) {
    Section(title, items) {
        items(items, key = { it.id }) { item ->
            val episode = item.type == "Episode"
            PosterCard(
                title = if (episode) item.seriesName ?: item.name else item.name,
                subtitle = if (episode) landscapeEpisodeLine(item) else item.productionYear?.toString(),
                imageModel = landscapeModel(item),
                progress = watchedFraction(item),
                downloaded = downloaded(item),
                played = isPlayed(item),
                width = LandscapeWidth,
                aspect = 16f / 9f,
                tag = "poster.${item.name}",
                enabled = available(item),
            ) { onOpen(item) }
        }
    }
}

/** "S1E3 - Name", as under the web's landscape cards. */
fun landscapeEpisodeLine(item: BaseItemDto): String {
    val numbers = listOfNotNull(item.parentIndexNumber?.let { "S$it" }, item.indexNumber?.let { "E$it" }).joinToString("")
    return if (numbers.isEmpty()) item.name else "$numbers - ${item.name}"
}

/** A My Media tile: the library's image dimmed under its name, or the web's dark blue with the name. */
@Composable
private fun LibraryTile(library: BaseItemDto, imageModel: Any?, onClick: () -> Unit) {
    Box(
        Modifier.width(LibraryTileWidth).aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp))
            .background(Color(0xFF004F6E))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("home.library.${library.name}"),
        contentAlignment = Alignment.Center,
    ) {
        if (imageModel != null) {
            AsyncImage(
                imageModel, contentDescription = null, contentScale = ContentScale.Crop,
                colorFilter = ColorFilter.tint(Color.Black.copy(alpha = 0.45f), BlendMode.Darken),
                modifier = Modifier.fillMaxSize(),
            )
        }
        Text(library.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color.White)
    }
}

private val LandscapeWidth = 272.dp
private val LibraryTileWidth = 264.dp
