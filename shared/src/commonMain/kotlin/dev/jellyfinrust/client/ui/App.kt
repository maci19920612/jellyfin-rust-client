package dev.jellyfinrust.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import dev.jellyfinrust.client.ui.components.Sidebar
import dev.jellyfinrust.client.ui.login.LoginModel
import dev.jellyfinrust.client.ui.login.LoginScreen
import dev.jellyfinrust.client.ui.navigation.Route
import dev.jellyfinrust.client.ui.navigation.SystemBackHandler
import dev.jellyfinrust.client.ui.navigation.routeFor
import dev.jellyfinrust.client.ui.player.PlayerScreen
import dev.jellyfinrust.client.ui.player.awaitPlaybackReports
import dev.jellyfinrust.client.ui.player.playerModel
import dev.jellyfinrust.client.ui.theme.JellyfinTheme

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
    val libraries by graph.sidebarLibraries.libraries.collectAsState()
    val posterWidth = posterWidthPx()
    val detailsPosterWidth = posterWidthPx(200.dp)
    val thumbWidth = posterWidthPx(160.dp)
    val posterFor: (BaseItemDto) -> Any? = { item -> session?.let { posterModel(it, item, posterWidth) } }
    val detailsPosterFor: (BaseItemDto) -> Any? = { item -> session?.let { posterModel(it, item, detailsPosterWidth) } }
    val backdropFor: (BaseItemDto) -> Any? = { item -> session?.let { backdropModel(it, item, BACKDROP_WIDTH_PX) } }
    val thumbFor: (BaseItemDto) -> Any? = { item -> session?.let { thumbModel(it, item, thumbWidth) } }
    val play: (BaseItemDto) -> Unit = { item -> navigator.push(Route.Player(item.id)) }
    val open: (BaseItemDto) -> Unit = { item -> routeFor(item)?.let(navigator::push) }

    JellyfinTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val entry = navigator.current
            val route = entry.route
            SystemBackHandler(enabled = navigator.handlesSystemBack) { navigator.systemBack() }
            // Clear of the status and navigation bars and the keyboard on Android and iOS; nothing on desktop.
            Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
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
                    // Not on the player, which has its own way out.
                    if (navigator.canGoBack && route !is Route.Player) {
                        BackButton({ navigator.pop() }, Modifier.padding(start = 4.dp, top = 4.dp))
                    }
                    Box(Modifier.weight(1f).fillMaxSize()) {
                        when (route) {
                            Route.Login -> LoginScreen(navigator.model(entry) { LoginModel(graph.sessionRepository) })
                            Route.Home -> HomeScreen(
                                // Coming back from the player, the refresh waits for its stop report.
                                navigator.model(entry) {
                                    HomeModel(
                                        graph.libraryRepository,
                                        onReload = graph.sidebarLibraries::retry,
                                        beforeRefresh = graph::awaitPlaybackReports,
                                    )
                                },
                                posterFor, open,
                            )
                            Route.Downloads -> Placeholder("Downloads", "screen.downloads")
                            is Route.Library -> LibraryScreen(
                                route.name,
                                // Coming back after playback, the played items are refreshed once its stop report is in.
                                navigator.model(entry) {
                                    LibraryModel(
                                        graph.libraryRepository, route.id, route.collectionType,
                                        beforeRefresh = graph::awaitPlaybackReports,
                                        changes = graph.watchStateChanges,
                                        byIds = graph.libraryRepository,
                                    )
                                },
                                posterFor,
                                open,
                            )
                            is Route.Movie -> MovieDetailsScreen(
                                navigator.model(entry) {
                                    // Coming back from the player, the refresh waits for its stop report.
                                    MovieDetailsModel(graph.libraryRepository, route.itemId, beforeRefresh = graph::awaitPlaybackReports)
                                },
                                backdropFor, detailsPosterFor, play,
                            ) {}
                            is Route.Series -> SeriesDetailsScreen(
                                navigator.model(entry) { SeriesDetailsModel(graph.libraryRepository, route.itemId, initialSeasonId = route.seasonId) },
                                backdropFor, detailsPosterFor, thumbFor, play,
                            )
                            is Route.Player -> PlayerScreen(
                                navigator.model(entry) { playerModel(graph, route.itemId) },
                                surface = { player, modifier -> graph.platform.VideoSurface(player, modifier) },
                                onClose = { navigator.pop() },
                            )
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
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}
