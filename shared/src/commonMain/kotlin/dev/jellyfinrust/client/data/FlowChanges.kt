package dev.jellyfinrust.client.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow

/**
 * The values of this state that differ from [initial], read when the caller starts watching.
 * Unlike `drop(1)`, a change made before the collector subscribes is still delivered.
 */
fun <T> StateFlow<T>.changesFrom(initial: T): Flow<T> = flow {
    var last = initial
    collect {
        if (it != last) {
            last = it
            emit(it)
        }
    }
}
