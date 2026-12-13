package dev.jellyfinrust.client.ui.downloads

import dev.jellyfinrust.client.download.DownloadControls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * What the download buttons do, run in [scope] (the app's, so leaving a screen doesn't cut a
 * series request short). A failure becomes a message on [errors] instead of being lost.
 */
class DownloadActions(private val controls: DownloadControls, private val scope: CoroutineScope) {
    private val failures = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val errors: SharedFlow<String> = failures.asSharedFlow()

    fun download(itemId: String) = run(START) { controls.requestItem(itemId) }
    fun downloadSeason(seriesId: String, seasonId: String) = run(START) { controls.requestSeason(seriesId, seasonId) }
    fun downloadSeries(seriesId: String) = run(START) { controls.requestSeries(seriesId) }
    fun pause(itemId: String) = run("Couldn't pause the download") { controls.pause(itemId) }
    fun resume(itemId: String) = run("Couldn't resume the download") { controls.resume(itemId) }
    fun delete(itemId: String) = run(DELETE) { controls.delete(itemId) }
    /** Deletes each of [itemIds], going on past one that fails, and reports the failures once. */
    fun deleteAll(itemIds: List<String>) {
        scope.launch {
            val errors = itemIds.mapNotNull { id ->
                try {
                    controls.delete(id)
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e
                }
            }
            if (errors.isNotEmpty()) {
                failures.tryEmit("Couldn't delete ${errors.size} of ${itemIds.size} downloads: ${errors.first().message ?: errors.first()}")
            }
        }
    }
    fun deleteSeries(seriesId: String) = run(DELETE) { controls.deleteSeries(seriesId) }

    private fun run(failure: String, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures.tryEmit("$failure: ${e.message ?: e}")
            }
        }
    }

    private companion object {
        const val START = "Couldn't start the download"
        const val DELETE = "Couldn't delete the download"
    }
}
