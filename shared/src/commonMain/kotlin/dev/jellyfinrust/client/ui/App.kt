package dev.jellyfinrust.client.ui

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import coil3.compose.setSingletonImageLoaderFactory
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.api.ApiUrls
import dev.jellyfinrust.client.api.BaseItemDto
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.ui.downloads.DownloadActions
import dev.jellyfinrust.client.ui.downloads.DownloadErrors
import dev.jellyfinrust.client.ui.downloads.DownloadsModel
import dev.jellyfinrust.client.ui.downloads.DownloadsScreen
import dev.jellyfinrust.client.ui.downloads.ItemDownloadSlot
import dev.jellyfinrust.client.ui.downloads.SeasonDownloadSlot
import dev.jellyfinrust.client.ui.downloads.SeriesDownloadSlot
import dev.jellyfinrust.client.ui.downloads.downloadedIds
import dev.jellyfinrust.client.ui.downloads.canOpen
import dev.jellyfinrust.client.data.ConnectionState
import dev.jellyfinrust.client.platform.LocalNetworkPermission
import dev.jellyfinrust.client.platform.LocalNetworkWay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import dev.jellyfinrust.client.ui.components.BackButton
import dev.jellyfinrust.client.ui.components.SidebarItem
import dev.jellyfinrust.client.ui.components.backdropModel
import dev.jellyfinrust.client.ui.components.thumbModel
import dev.jellyfinrust.client.ui.components.landscapeModel
import dev.jellyfinrust.client.ui.details.MovieDetailsModel
import dev.jellyfinrust.client.ui.details.MovieDetailsScreen
import dev.jellyfinrust.client.ui.details.SeriesDetailsModel
import dev.jellyfinrust.client.ui.details.SeriesDetailsScreen
import dev.jellyfinrust.client.ui.components.libraryModel
import dev.jellyfinrust.client.ui.components.posterModel
import dev.jellyfinrust.client.ui.components.posterWidthPx
import dev.jellyfinrust.client.ui.home.HomeModel
import dev.jellyfinrust.client.ui.home.HomeScreen
import dev.jellyfinrust.client.ui.images.buildImageLoader
import dev.jellyfinrust.client.ui.library.LibraryModel
import dev.jellyfinrust.client.ui.library.LibraryScreen
import dev.jellyfinrust.client.ui.library.availableOffline
import dev.jellyfinrust.client.ui.theme.AppIcons
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import dev.jellyfinrust.client.ui.components.LocalContentInsets
import dev.jellyfinrust.client.ui.components.SystemBarScrims
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.heightIn
import dev.jellyfinrust.client.ui.components.appInsets
import dev.jellyfinrust.client.ui.components.imeInsets
import dev.jellyfinrust.client.ui.components.withoutTop
import dev.jellyfinrust.client.ui.components.NavShell
import dev.jellyfinrust.client.ui.components.OfflineIndicator
import dev.jellyfinrust.client.ui.components.ScreenTitle
import dev.jellyfinrust.client.ui.components.Sidebar
import dev.jellyfinrust.client.ui.login.LoginModel
import dev.jellyfinrust.client.ui.login.LoginScreen
import dev.jellyfinrust.client.ui.navigation.Route
import dev.jellyfinrust.client.ui.navigation.dropDoubleClicksIntoSettings
import dev.jellyfinrust.client.ui.navigation.SystemBackHandler
import dev.jellyfinrust.client.ui.navigation.routeFor
import dev.jellyfinrust.client.ui.player.PlayerScreen
import dev.jellyfinrust.client.ui.player.TakenOverDialog
import dev.jellyfinrust.client.ui.player.awaitPlaybackReports
import dev.jellyfinrust.client.ui.player.offlineFlag
import dev.jellyfinrust.client.ui.player.playerModel
import dev.jellyfinrust.client.ui.settings.SettingDetailsScreen
import dev.jellyfinrust.client.ui.settings.SettingsScreen
import dev.jellyfinrust.client.ui.settings.settingsTitle
import dev.jellyfinrust.client.ui.theme.JellyfinTheme

/** How often the way to a server that doesn't answer is looked up again while the local network permission is missing. */
private const val LOOK_AGAIN_MS = 15_000L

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

    // Screens that failed while the server was away load by themselves once it answers.
    LaunchedEffect(graph) {
        graph.connectivity.state.collect { if (it == ConnectionState.Online) navigator.onServerBack() }
    }

    val localNetworkAccess = graph.platform.localNetworkAccess
    val localNetworkStatus by localNetworkAccess.statusFlow.collectAsState()
    val connection = graph.connectivity.state.collectAsState()
    // The server to look at while the permission is missing and it doesn't answer.
    val unreached = session?.serverUrl?.takeIf { localNetworkStatus != LocalNetworkPermission.Granted && connection.value != ConnectionState.Online }
    val onScreen = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.STARTED)
    // The way there changes without the connection's state telling: the Wi-Fi comes up, a VPN goes, a slow lookup works the next time.
    val needsLocalNetwork by produceState(false, unreached, onScreen) {
        if (unreached == null) value = false
        if (unreached == null || !onScreen) return@produceState
        val again = flow {
            while (true) {
                emit(Unit)
                delay(LOOK_AGAIN_MS)
            }
        }
        merge(localNetworkAccess.networkChanges, again).conflate().collect { value = localNetworkAccess.wayTo(unreached) != LocalNetworkWay.None }
    }
    val localNetworkBlocked = needsLocalNetwork && unreached != null
    val appUiScope = rememberCoroutineScope()
    LaunchedEffect(localNetworkAccess) {
        // Allowed or refused since: see at once whether the server can be reached now.
        localNetworkAccess.statusFlow.drop(1).collect { graph.connectivity.reportFailure() }
    }

    setSingletonImageLoaderFactory { context -> buildImageLoader(context, graph.imageHttp, graph.platform.dirs) }
    val libraries by graph.sidebarLibraries.libraries.collectAsState()
    val downloadActions = remember(graph) { DownloadActions(graph.downloadManager, graph.scope, onAsked = graph.platform.downloadBackground::askToNotify) }
    // One query for every download on screen. Read only inside slots and posters, so progress redraws just them.
    val downloadRows = remember(graph) { graph.downloadManager.downloads() }.collectAsState(emptyList())
    val downloadsById = remember { derivedStateOf { downloadRows.value.associateBy { it.itemId } } }
    val downloadedIds = remember { derivedStateOf { downloadedIds(downloadRows.value) } }
    val activeDownloads by remember {
        derivedStateOf { downloadRows.value.count { it.state == DownloadState.Queued || it.state == DownloadState.Downloading } }
    }
    val isDownloaded: (BaseItemDto) -> Boolean = { it.id in downloadedIds.value }
    // Offline, what isn't downloaded is greyed and can't be opened; the saved library still shows it.
    val available: (BaseItemDto) -> Boolean = { canOpen(it, connection.value == ConnectionState.Offline, downloadedIds.value) }
    val posterWidth = posterWidthPx()
    val downloadsPosterWidth = posterWidthPx(48.dp)
    val detailsPosterWidth = posterWidthPx(200.dp)
    val thumbWidth = posterWidthPx(160.dp)
    val posterFor: (BaseItemDto) -> Any? = { item -> session?.let { posterModel(it, item, posterWidth) } }
    val detailsPosterFor: (BaseItemDto) -> Any? = { item -> session?.let { posterModel(it, item, detailsPosterWidth) } }
    val backdropFor: (BaseItemDto) -> Any? = { item -> session?.let { backdropModel(it, item, BACKDROP_WIDTH_PX) } }
    val thumbFor: (BaseItemDto) -> Any? = { item -> session?.let { thumbModel(it, item, thumbWidth) } }
    val landscapeWidth = posterWidthPx(272.dp)
    val landscapeFor: (BaseItemDto) -> Any? = { item -> session?.let { landscapeModel(it, item, landscapeWidth) } }
    val libraryWidth = posterWidthPx(264.dp)
    val libraryImageFor: (BaseItemDto, BaseItemDto?) -> Any? = { library, cover -> session?.let { libraryModel(it, library, cover, libraryWidth) } }
    val play: (BaseItemDto) -> Unit = { item -> navigator.push(Route.Player(item.id)) }
    val restart: (BaseItemDto) -> Unit = { item -> navigator.push(Route.Player(item.id, restart = true)) }
    val open: (BaseItemDto) -> Unit = { item -> routeFor(item)?.let(navigator::push) }

    val overscrollEffects by graph.settings.overscrollEffects.value.collectAsState()
    val platformHasOverscroll = LocalOverscrollFactory.current != null // read outside the theme, which turns it off
    JellyfinTheme(overscrollEffects) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val entry = navigator.current
            val route = entry.route
            val title = settingsTitle(route)
            SystemBackHandler(enabled = navigator.handlesSystemBack) { navigator.systemBack() }
            val screen: @Composable (Boolean) -> Unit = { compact ->
                Column(Modifier.fillMaxSize()) {
                    val insets = LocalContentInsets.current
                    val direction = LocalLayoutDirection.current
                    // A bar of its own, so nothing overlaps the button (accessibility hit-tests ignore z-order).
                    // Not on the player, which has its own way out; in the narrow bar it sits by the hamburger.
                    val backBar = navigator.canGoBack && route !is Route.Player && !compact
                    val barTitle = title.takeIf { !compact } // the narrow bar has it otherwise
                    val topBar = backBar || barTitle != null
                    if (topBar) {
                        // Below the status bar, so the button is not under it.
                        Row(
                            Modifier.padding(
                                start = 4.dp + insets.calculateStartPadding(direction),
                                top = 4.dp + insets.calculateTopPadding(),
                                end = insets.calculateEndPadding(direction),
                            ).then(if (barTitle != null) Modifier.heightIn(min = 52.dp) else Modifier),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (backBar) BackButton({ navigator.pop() })
                            barTitle?.let { ScreenTitle(it, Modifier.padding(start = if (backBar) 12.dp else 20.dp, end = 24.dp, top = 6.dp, bottom = 6.dp)) }
                        }
                    }
                    // Home says why its items are greyed; not while the state is still Unknown, which would flash at startup.
                    // A missing local-network permission shows right away: a blocked connection fails only after its timeout.
                    val offlineOnHome = route == Route.Home && (connection.value == ConnectionState.Offline || localNetworkBlocked)
                    // In place on every screen in the shell, so coming back to Home from one of them changes its live region and is announced.
                    OfflineIndicator(
                        offlineOnHome,
                        insets = if (topBar) insets.withoutTop() else insets,
                        localNetworkDenied = localNetworkBlocked,
                        localNetworkPermanentlyDenied = localNetworkStatus == LocalNetworkPermission.PermanentlyDenied,
                        onLocalNetworkAction = if (localNetworkBlocked) {
                            {
                                appUiScope.launch {
                                    val answer = localNetworkAccess.ensureAllowed()
                                    // Android didn't ask: only its settings are left.
                                    if (!answer.asked && answer.permission != LocalNetworkPermission.Granted) localNetworkAccess.openSettings()
                                }
                            }
                        } else {
                            null
                        },
                    )
                    // The bar or the strip above the screen has taken the top inset; otherwise the screen keeps clear of it itself.
                    CompositionLocalProvider(LocalContentInsets provides if (topBar || offlineOnHome) insets.withoutTop() else insets) {
                    Box(Modifier.weight(1f).fillMaxSize().dropDoubleClicksIntoSettings(navigator)) {
                        when (route) {
                            Route.Login -> LoginScreen(
                                navigator.model(entry) { LoginModel(graph.sessionRepository) },
                                onOpenSettings = if (localNetworkAccess.isRequired) {
                                    { localNetworkAccess.openSettings() }
                                } else {
                                    null
                                },
                            )
                            Route.Home -> HomeScreen(
                                // Coming back from the player, the refresh waits for its stop report.
                                navigator.model(entry) {
                                    HomeModel(
                                        graph.libraryRepository,
                                        onReload = graph.sidebarLibraries::retry,
                                        beforeRefresh = graph::awaitPlaybackReports,
                                        saved = graph.libraryRepository.saved,
                                        checkServer = graph.libraryRepository::checkServer,
                                        playingElsewhere = graph.playbackTransfer::elsewhere,
                                        elsewhereChanges = graph.playbackTransfer.changes,
                                        offline = offlineFlag(graph.connectivity.state),
                                    )
                                },
                                posterFor, open, isDownloaded,
                                landscapeModel = landscapeFor,
                                libraryModel = libraryImageFor,
                                onOpenLibrary = { library -> navigator.push(Route.Library(library.id, library.name, library.collectionType)) },
                                available = available,
                                onContinueHere = { navigator.push(Route.Player(it.item.id, from = it)) },
                            )
                            Route.Downloads -> DownloadsScreen(
                                navigator.model(entry) { DownloadsModel(graph.downloadManager) },
                                remotePoster = { id ->
                                    session?.let { ApiUrls.image(it.serverUrl, id, tag = null, fillWidth = downloadsPosterWidth, fillHeight = downloadsPosterWidth * 3 / 2) }
                                },
                                onPlay = { id -> navigator.push(Route.Player(id)) },
                                onPause = downloadActions::pause,
                                onResume = downloadActions::resume,
                                onCancel = downloadActions::cancel,
                                onDelete = downloadActions::delete,
                                onDeleteAll = downloadActions::deleteAll,
                            )
                            Route.Settings -> SettingsScreen(graph.settings, platformHasOverscroll, onOpen = { if (navigator.current === entry) navigator.push(it) })
                            is Route.SettingDetails -> SettingDetailsScreen(route, graph.settings)
                            is Route.Library -> LibraryScreen(
                                route.name,
                                // Coming back after playback, the played items are refreshed once its stop report is in.
                                navigator.model(entry) {
                                    LibraryModel(
                                        graph.libraryRepository, route.id, route.collectionType,
                                        beforeRefresh = graph::awaitPlaybackReports,
                                        changes = graph.watchStateChanges,
                                        byIds = graph.libraryRepository,
                                        fromServer = graph.libraryRepository.pageFromServer,
                                        checkServer = graph.libraryRepository::checkServer,
                                        available = availableOffline(
                                            route.id, route.collectionType, graph.connectivity.state, graph.downloadManager,
                                            graph.sidebarLibraries.libraries, graph.libraryRepository,
                                        ),
                                    )
                                },
                                posterFor,
                                open,
                                isDownloaded,
                                available,
                            )
                            is Route.Movie -> MovieDetailsScreen(
                                navigator.model(entry) {
                                    // Coming back from the player, the refresh waits for its stop report.
                                    MovieDetailsModel(
                                        graph.libraryRepository.fromServer, route.itemId, beforeRefresh = graph::awaitPlaybackReports,
                                        saved = graph.libraryRepository.saved, checkServer = graph.libraryRepository::checkServer,
                                    )
                                },
                                backdropFor, detailsPosterFor, play, restart,
                            ) { item -> ItemDownloadSlot(item, downloadsById.value, downloadActions) }
                            is Route.Series -> SeriesDetailsScreen(
                                navigator.model(entry) { // Coming back from the player, the refresh waits for its stop report and takes only the watched episodes.
                                    SeriesDetailsModel(
                                        graph.libraryRepository.fromServer, route.itemId, initialSeasonId = route.seasonId,
                                        beforeRefresh = graph::awaitPlaybackReports, changes = graph.watchStateChanges, byIds = graph.libraryRepository,
                                        saved = graph.libraryRepository.saved, checkServer = graph.libraryRepository::checkServer,
                                    ) },
                                backdropFor, detailsPosterFor, thumbFor, play,
                                onRestartEpisode = restart,
                                seriesDownloadSlot = { data ->
                                    SeriesDownloadSlot(data, downloadRows.value, downloadActions, graph.libraryRepository::episodeCount)
                                },
                                seasonDownloadSlot = { data ->
                                    SeasonDownloadSlot(data, downloadRows.value, downloadActions, graph.libraryRepository::seasonEpisodeIds)
                                },
                                episodeDownloadSlot = { episode -> ItemDownloadSlot(episode, downloadsById.value, downloadActions, compact = true) },
                                available = available,
                            )
                            is Route.Player -> PlayerScreen(
                                navigator.model(entry) { playerModel(graph, route.itemId, route.restart, from = route.from) },
                                surface = { player, modifier -> graph.platform.VideoSurface(player, modifier) },
                                // Not when the player left by itself (its end) a moment before the button was pressed.
                                onClose = { if (navigator.current === entry) navigator.pop() },
                                swipeLevels = graph.platform.swipeLevels,
                                onKeepScreenOn = { graph.platform.setKeepScreenOn(it) },
                            )
                        }
                        DownloadErrors(downloadActions, Modifier.align(Alignment.BottomCenter))
                    }
                    }
                }
            }
            // Drawn behind the system bars (Android and iOS; nothing on desktop): scrolling content shows under a
            // semi-transparent scrim, and what must stay reachable keeps clear through [LocalContentInsets].
            Box(Modifier.fillMaxSize()) {
                if (route is Route.Player) {
                    // The bars are hidden while it plays, leaving only a display cutout to keep clear of; the
                    // transient bars and the title bar of an error screen keep clear of the bars through the same insets.
                    Box(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(appInsets())) { screen(false) }
                } else if (route == Route.Login) {
                    // The keyboard is padded by the screen itself, outside its scroll area, so it is left out here.
                    CompositionLocalProvider(LocalContentInsets provides appInsets().exclude(imeInsets()).asPaddingValues()) { screen(false) }
                } else {
                    NavShell(
                        navigation = { modifier, close, sideInsets ->
                            Sidebar(
                                homeSelected = route == Route.Home,
                                downloadsSelected = route == Route.Downloads,
                                downloadsBadge = activeDownloads,
                                onHome = { close(); navigator.resetTo(Route.Home) },
                                onDownloads = { close(); navigator.resetTo(Route.Downloads) },
                                onSignOut = { close(); graph.signOut() }, // outlives the window; desktop waits for it at exit
                                modifier = modifier,
                                insets = sideInsets,
                                settingsSelected = route == Route.Settings || route is Route.SettingDetails,
                                onSettings = { close(); navigator.resetTo(Route.Settings) },
                            ) {
                                for (library in libraries) {
                                    SidebarItem(
                                        icon = if (library.collectionType == "tvshows") AppIcons.Tv else AppIcons.Movie,
                                        label = library.name,
                                        selected = (route as? Route.Library)?.id == library.id,
                                        onClick = { close(); navigator.resetTo(Route.Library(library.id, library.name, library.collectionType)) },
                                        tag = "nav.library.${library.name}",
                                    )
                                }
                            }
                        },
                        title = title,
                        barExtra = { if (navigator.canGoBack) BackButton({ navigator.pop() }) },
                        topLevel = route == Route.Home || route is Route.Library || route == Route.Downloads || route == Route.Settings,
                        content = screen,
                    )
                }
                SystemBarScrims()
            }
            // Over the screen behind the player, once that is left.
            val takenOver by graph.takenOver.current.collectAsState()
            takenOver?.takeIf { route !is Route.Player && route != Route.Login }?.let { TakenOverDialog(it, graph.takenOver::dismiss) }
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
