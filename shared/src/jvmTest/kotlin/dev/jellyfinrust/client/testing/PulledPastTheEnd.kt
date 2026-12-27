package dev.jellyfinrust.client.testing

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity

/** Stands in for the overscroll effect of Android or iOS (desktop has none): it draws nothing, and [pulled] says whether it had something to show. */
class PulledPastTheEnd : OverscrollFactory {
    var pulled = false

    override fun createOverscrollEffect(): OverscrollEffect = object : OverscrollEffect {
        override val isInProgress = false

        override fun applyToScroll(delta: Offset, source: NestedScrollSource, performScroll: (Offset) -> Offset): Offset {
            val used = performScroll(delta)
            if (used != delta) pulled = true
            return used
        }

        override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
            performFling(velocity)
        }
    }

    override fun hashCode() = System.identityHashCode(this)
    override fun equals(other: Any?) = this === other
}
