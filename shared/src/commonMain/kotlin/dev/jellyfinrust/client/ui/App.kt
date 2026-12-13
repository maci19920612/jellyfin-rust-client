package dev.jellyfinrust.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.jellyfinrust.client.AppGraph
import dev.jellyfinrust.client.ui.components.Sidebar
import dev.jellyfinrust.client.ui.login.LoginModel
import dev.jellyfinrust.client.ui.login.LoginScreen
import dev.jellyfinrust.client.ui.navigation.Navigator
import dev.jellyfinrust.client.ui.navigation.Route
import dev.jellyfinrust.client.ui.theme.JellyfinTheme
import kotlinx.coroutines.launch

/** The root of the UI on every platform. */
@Composable
fun App(graph: AppGraph) {
    val session by graph.sessionRepository.session.collectAsState()
    val navigator = remember { Navigator(if (session == null) Route.Login else Route.Home) }
    val scope = rememberCoroutineScope()
    DisposableEffect(navigator) { onDispose { navigator.disposeAll() } }

    LaunchedEffect(session == null) {
        val onLogin = navigator.current.route == Route.Login
        if (session == null && !onLogin) navigator.resetTo(Route.Login)
        if (session != null && onLogin) navigator.resetTo(Route.Home)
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
                        onSignOut = { scope.launch { graph.sessionRepository.signOut() } },
                    )
                }
                Box(Modifier.weight(1f).fillMaxSize()) {
                    when (route) {
                        Route.Login -> LoginScreen(navigator.model(entry) { LoginModel(graph.sessionRepository) })
                        Route.Home -> Placeholder("Home", "screen.home")
                        Route.Downloads -> Placeholder("Downloads", "screen.downloads")
                        is Route.Library -> Placeholder(route.name, "screen.library")
                        is Route.Movie -> Placeholder("Movie", "screen.movie")
                        is Route.Series -> Placeholder("Series", "screen.series")
                        is Route.Player -> Placeholder("Player", "screen.player")
                    }
                }
            }
        }
    }
}

@Composable
private fun Placeholder(title: String, tag: String) {
    Box(Modifier.fillMaxSize().testTag(tag), contentAlignment = Alignment.Center) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
    }
}
