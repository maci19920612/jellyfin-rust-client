package dev.jellyfinrust.client.ui.navigation

import dev.jellyfinrust.client.api.BaseItemDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RouteForTest {
    private fun item(type: String, seriesId: String? = null) = BaseItemDto(id = "i1", name = "x", type = type, seriesId = seriesId)

    @Test
    fun playableAndBrowsableTypes() {
        assertEquals(Route.Movie("i1"), routeFor(item("Movie")))
        assertEquals(Route.Movie("i1"), routeFor(item("Video")))
        assertEquals(Route.Series("i1"), routeFor(item("Series")))
        assertEquals(Route.Series("s9", seasonId = "i1"), routeFor(item("Season", seriesId = "s9")))
        assertEquals(Route.Player("i1"), routeFor(item("Episode")))
    }

    @Test
    fun othersHaveNoScreen() {
        assertNull(routeFor(item("BoxSet")))
        assertNull(routeFor(item("Folder")))
        assertNull(routeFor(item("Season")))
        assertNull(routeFor(item("")))
    }
}
