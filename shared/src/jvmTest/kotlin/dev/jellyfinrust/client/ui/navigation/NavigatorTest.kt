package dev.jellyfinrust.client.ui.navigation

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NavigatorTest {
    private class Model : ScreenModel(Dispatchers.Unconfined) {
        var disposed = false
        var serverBacks = 0
        private val status = MutableStateFlow(LoadStatus.Failed)
        override val loadStatus get() = status
        override fun retryFailed() {
            serverBacks++
            status.value = LoadStatus.Loaded
        }
        override fun dispose() {
            disposed = true
            super.dispose()
        }
    }

    @Test
    fun pushPop() {
        val nav = Navigator(Route.Home)
        nav.push(Route.Movie("m1"))
        assertEquals(Route.Movie("m1"), nav.current.route)
        assertTrue(nav.pop())
        assertEquals(Route.Home, nav.current.route)
    }

    @Test
    fun theServerComingBackReachesEveryOpenScreenAndNoClosedOne() {
        val nav = Navigator(Route.Home)
        val home = nav.model(nav.current) { Model() }
        nav.push(Route.Movie("m1"))
        val closed = nav.model(nav.current) { Model() }
        nav.pop()
        nav.push(Route.Movie("m2"))
        val open = nav.model(nav.current) { Model() }
        nav.onServerBack()
        assertEquals(listOf(1, 0, 1), listOf(home.serverBacks, closed.serverBacks, open.serverBacks))
    }

    @Test
    fun canGoBackOnlyAboveTheRoot() {
        val nav = Navigator(Route.Home)
        assertFalse(nav.canGoBack)
        nav.push(Route.Movie("m1"))
        assertTrue(nav.canGoBack)
        nav.pop()
        assertFalse(nav.canGoBack)
    }

    @Test
    fun systemBackFromATopLevelScreenGoesHome() {
        val nav = Navigator(Route.Home)
        nav.resetTo(Route.Library("l1", "Movies", "movies"))
        assertTrue(nav.handlesSystemBack)
        assertTrue(nav.systemBack())
        assertEquals(Route.Home, nav.current.route)
        assertFalse(nav.handlesSystemBack) // Back on Home leaves the app
    }

    @Test
    fun systemBackPopsWhenThereIsSomethingToPop() {
        val nav = Navigator(Route.Home)
        nav.resetTo(Route.Downloads)
        nav.push(Route.Movie("m1"))
        assertTrue(nav.systemBack())
        assertEquals(Route.Downloads, nav.current.route)
    }

    @Test
    fun systemBackOnLoginLeavesTheApp() {
        assertFalse(Navigator(Route.Login).handlesSystemBack)
    }

    @Test
    fun popOnRootReturnsFalse() {
        val nav = Navigator(Route.Home)
        assertFalse(nav.pop())
        assertEquals(Route.Home, nav.current.route)
    }

    @Test
    fun modelIsReusedForSameEntry() {
        val nav = Navigator(Route.Home)
        val first = nav.model(nav.current) { Model() }
        val second = nav.model(nav.current) { Model() }
        assertSame(first, second)
    }

    @Test
    fun popDisposesModel() {
        val nav = Navigator(Route.Home)
        nav.push(Route.Movie("m1"))
        val model = nav.model(nav.current) { Model() }
        nav.pop()
        assertTrue(model.disposed)
    }

    @Test
    fun resetToDisposesModels() {
        val nav = Navigator(Route.Home)
        val home = nav.model(nav.current) { Model() }
        nav.push(Route.Movie("m1"))
        val movie = nav.model(nav.current) { Model() }
        nav.resetTo(Route.Login)
        assertTrue(home.disposed && movie.disposed)
        assertEquals(listOf<Route>(Route.Login), nav.entries.map { it.route })
    }

    @Test
    fun disposeAllDisposesEveryModel() {
        val nav = Navigator(Route.Home)
        val home = nav.model(nav.current) { Model() }
        nav.push(Route.Movie("m1"))
        val movie = nav.model(nav.current) { Model() }
        nav.disposeAll()
        assertTrue(home.disposed && movie.disposed)
    }

    @Test
    fun sameRouteTwiceGetsSeparateModels() {
        val nav = Navigator(Route.Home)
        nav.push(Route.Movie("m1"))
        val a = nav.model(nav.current) { Model() }
        nav.push(Route.Movie("m1"))
        val b = nav.model(nav.current) { Model() }
        assertFalse(a === b)
    }
}
