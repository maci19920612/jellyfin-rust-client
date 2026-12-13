package dev.jellyfinrust.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import coil3.compose.setSingletonImageLoaderFactory
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.api.BaseItemDto
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.ui.components.BackButton
import dev.jellyfinrust.client.ui.components.SidebarItem
import dev.jellyfinrust.client.ui.components.backdropModel
import dev.jellyfinrust.client.ui.components.thumbModel
import dev.jellyfinrust.client.ui.details.MovieDetailsModel
import dev.jellyfinrust.client.ui.details.MovieDetailsScreen
import dev.jellyfinrust.client.ui.details.SeriesDetailsModel
import dev.jellyfinrust.client.ui.details.SeriesDetailsScreen
import dev.jellyfinrust.client.ui.components.posterModel
import dev.jellyfinrust.client.ui.components.posterWidthPx
import dev.jellyfinrust.client.ui.home.HomeModel
import dev.jellyfinrust.client.ui.home.HomeScreen
import dev.jellyfinrust.client.ui.images.buildImageLoader
import dev.jellyfinrust.client.ui.library.LibraryModel
import dev.jellyfinrust.client.ui.library.LibraryScreen
import dev.jellyfinrust.client.ui.theme.AppIcons
import kotlinx.coroutines.CancellationException
import dev.jellyfinrust.client.ui.components.Sidebar
import dev.jellyfinrust.client.ui.login.LoginModel
import dev.jellyfinrust.client.ui.login.LoginScreen
import dev.jellyfinrust.client.ui.navigation.Route
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlinx.coroutines.launch

/** The root of the UI on every platform. */
@Composable
fun App(graph: AppGraph) {
    val session by graph.sessionRepository.session.collectAsState()
    val navigator = graph.navigator

    LaunchedEffect(session == null) {
        val onLogin = navigator.current.route == Route.Login
        if (session == null && !onLogin) navigator.resetTo(Route.Login)
        if (session != null && onLogin) navigator.resetTo(Route.Home)
    }

    setSingletonImageLoaderFactory { context -> buildImageLoader(context, graph.imageHttp, graph.platform.dirs) }
    var libraries by remember { mutableStateOf(emptyList<BaseItemDto>()) }
    LaunchedEffect(session?.token) {
        libraries = if (session == null) emptyList() else try {
            graph.libraryRepository.libraries()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList() // the home screen shows the error and a retry
        }
    }
    val posterWidth = posterWidthPx()
    val detailsPosterWidth = posterWidthPx(200.dp)
    val thumbWidth = posterWidthPx(160.dp)
    val posterFor: (BaseItemDto) -> Any? = { item -> session?.let { posterModel(it, item, posterWidth) } }
    val detailsPosterFor: (BaseItemDto) -> Any? = { item -> session?.let { posterModel(it, item, detailsPosterWidth) } }
    val backdropFor: (BaseItemDto) -> Any? = { item -> session?.let { backdropModel(it, item, BACKDROP_WIDTH_PX) } }
    val thumbFor: (BaseItemDto) -> Any? = { item -> session?.let { thumbModel(it, item, thumbWidth) } }
    val play: (BaseItemDto) -> Unit = { item -> navigator.push(Route.Player(item.id)) }
    val open: (BaseItemDto) -> Unit = { item ->
        when (item.type) {
            "Series" -> navigator.push(Route.Series(item.id))
            "Episode" -> navigator.push(Route.Player(item.id))
            else -> navigator.push(Route.Movie(item.id))
        }
    }

    JellyfinTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val entry = navigator.current
            val route = entry.route
            Row(Modifier.fillMaxSize()) {
                if (route != Route.Login && route !is Route.Player) {
                    Sidebar(
                        homeSelected = route == Route.Home,
                        downloadsSelected = route == Route.Downloads,
                        downloadsBadge = 0,
                        onHome = { navigator.resetTo(Route.Home) },
                        onDownloads = { navigator.resetTo(Route.Downloads) },
                        onSignOut = graph::signOut, // outlives the window; desktop waits for it at exit
                    ) {
                        for (library in libraries) {
                            SidebarItem(
                                icon = if (library.collectionType == "tvshows") AppIcons.Tv else AppIcons.Movie,
                                label = library.name,
                                selected = (route as? Route.Library)?.id == library.id,
                                onClick = { navigator.resetTo(Route.Library(library.id, library.name, library.collectionType)) },
                                tag = "nav.library.${library.name}",
                            )
                        }
                    }
                }
                Column(Modifier.weight(1f).fillMaxSize()) {
                    // A bar of its own, so nothing overlaps the button (accessibility hit-tests ignore z-order).
                    if (navigator.entries.size > 1 && route !is Route.Player) {
                        BackButton({ navigator.pop() }, Modifier.padding(start = 4.dp, top = 4.dp))
                    }
                    Box(Modifier.weight(1f).fillMaxSize()) {
                        when (route) {
                            Route.Login -> LoginScreen(navigator.model(entry) { LoginModel(graph.sessionRepository) })
                            Route.Home -> HomeScreen(navigator.model(entry) { HomeModel(graph.libraryRepository) }, posterFor, open)
                            Route.Downloads -> Placeholder("Downloads", "screen.downloads")
                            is Route.Library -> LibraryScreen(
                                route.name,
                                navigator.model(entry) { LibraryModel(graph.libraryRepository, route.id, route.collectionType) },
                                posterFor,
                                open,
                            )
                            is Route.Movie -> MovieDetailsScreen(
                                navigator.model(entry) { MovieDetailsModel(graph.libraryRepository, route.itemId) },
                                backdropFor, detailsPosterFor, play,
                            ) {}
                            is Route.Series -> SeriesDetailsScreen(
                                navigator.model(entry) { SeriesDetailsModel(graph.libraryRepository, route.itemId) },
                                backdropFor, detailsPosterFor, thumbFor, play,
                            )
                            is Route.Player -> Placeholder("Player", "screen.player")
                        }
                    }
                }
            }
        }
    }
}

/** Backdrops are shown dimmed behind the header; this width keeps them sharp enough and small. */
private const val BACKDROP_WIDTH_PX = 1280

@Composable
private fun Placeholder(title: String, tag: String) {
    Box(Modifier.fillMaxSize().testTag(tag), contentAlignment = Alignment.Center) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
    }
}
