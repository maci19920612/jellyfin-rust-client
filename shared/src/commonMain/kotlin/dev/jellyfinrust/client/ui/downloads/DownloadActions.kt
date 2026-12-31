package dev.jellyfinrust.client.ui.downloads

import dev.jellyfinrust.client.download.DownloadControls
import dev.jellyfinrust.client.download.DownloadsNotDeleted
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
class DownloadActions(
    private val controls: DownloadControls,
    private val scope: CoroutineScope,
    /** A download was just asked for, on the caller's thread: the moment to ask whether the app may notify about it. */
    private val onAsked: () -> Unit = {},
) {
    private val failures = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val errors: SharedFlow<String> = failures.asSharedFlow()

    fun download(itemId: String) = request { controls.requestItem(itemId) }
    fun downloadSeason(seriesId: String, seasonId: String) = request { controls.requestSeason(seriesId, seasonId) }
    fun downloadSeries(seriesId: String) = request { controls.requestSeries(seriesId) }
    fun pause(itemId: String) = run("Couldn't pause the download") { controls.pause(itemId) }
    fun resume(itemId: String) = run("Couldn't resume the download") { controls.resume(itemId) }
    /** Leaves a download that has finished by now, which [delete] doesn't. */
    fun cancel(itemId: String) = run("Couldn't cancel the download") { controls.cancel(itemId) }
    fun delete(itemId: String) = run(DELETE) { controls.delete(itemId) }
    /**
     * Deletes each of [itemIds] as one batch, for the account signed in now (a sign-in meanwhile never
     * deletes the next account's), going on past one that fails, and reports the failures once.
     */
    fun deleteAll(itemIds: List<String>) {
        scope.launch {
            try {
                controls.deleteItems(itemIds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: DownloadsNotDeleted) {
                failures.tryEmit(e.message ?: DELETE)
            } catch (e: Exception) {
                failures.tryEmit("$DELETE: ${e.message ?: e}")
            }
        }
    }
    fun deleteSeries(seriesId: String) = run(DELETE) { controls.deleteSeries(seriesId) }

    private fun request(block: suspend () -> Unit) {
        onAsked()
        run(START, block)
    }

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
