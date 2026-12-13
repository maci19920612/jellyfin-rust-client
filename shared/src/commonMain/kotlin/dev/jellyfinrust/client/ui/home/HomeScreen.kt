package dev.jellyfinrust.client.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.HomeData
import dev.jellyfinrust.client.ui.components.EmptyView
import dev.jellyfinrust.client.ui.components.Loadable
import dev.jellyfinrust.client.ui.components.LoadableContent
import dev.jellyfinrust.client.ui.components.PosterCard
import dev.jellyfinrust.client.ui.components.posterSubtitle
import dev.jellyfinrust.client.ui.components.watchedFraction

@Composable
fun HomeScreen(
    model: HomeModel,
    posterModel: (BaseItemDto) -> Any?,
    onOpen: (BaseItemDto) -> Unit,
    downloaded: (BaseItemDto) -> Boolean = { false },
) {
    val state by model.state.collectAsState()
    LaunchedEffect(model) { model.onShown() }
    HomeContent(state, posterModel, onOpen, model::reload, downloaded)
}

@Composable
fun HomeContent(
    state: Loadable<HomeData>,
    posterModel: (BaseItemDto) -> Any?,
    onOpen: (BaseItemDto) -> Unit,
    onRetry: () -> Unit,
    downloaded: (BaseItemDto) -> Boolean = { false },
) {
    Box(Modifier.fillMaxSize().testTag("screen.home")) { HomeBody(state, posterModel, onOpen, onRetry, downloaded) }
}

@Composable
private fun HomeBody(
    state: Loadable<HomeData>,
    posterModel: (BaseItemDto) -> Any?,
    onOpen: (BaseItemDto) -> Unit,
    onRetry: () -> Unit,
    downloaded: (BaseItemDto) -> Boolean,
) {
    LoadableContent(state, onRetry) { data ->
        if (data.resume.isEmpty() && data.latest.isEmpty()) {
            EmptyView("Nothing here yet. Add media to a library on the server.")
            return@LoadableContent
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            if (data.resume.isNotEmpty()) {
                item(key = "resume") { Section("Continue watching", data.resume, posterModel, onOpen, downloaded) }
            }
            items(data.latest, key = { "latest-${it.library.id}" }) { row ->
                Section("Latest in ${row.library.name}", row.items, posterModel, onOpen, downloaded)
            }
        }
    }
}

@Composable
private fun Section(
    title: String,
    items: List<BaseItemDto>,
    posterModel: (BaseItemDto) -> Any?,
    onOpen: (BaseItemDto) -> Unit,
    downloaded: (BaseItemDto) -> Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            items(items, key = { it.id }) { item ->
                PosterCard(
                    title = if (item.type == "Episode") item.name else item.name,
                    subtitle = posterSubtitle(item),
                    imageModel = posterModel(item),
                    progress = watchedFraction(item),
                    downloaded = downloaded(item),
                ) { onOpen(item) }
            }
        }
    }
}
