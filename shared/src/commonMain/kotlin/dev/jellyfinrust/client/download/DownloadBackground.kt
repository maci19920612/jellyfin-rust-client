package dev.jellyfinrust.client.download

import dev.jellyfinrust.client.api.ApiJson
import dev.jellyfinrust.client.data.db.ActiveDownload
import dev.jellyfinrust.client.data.db.DownloadEntity
import dev.jellyfinrust.client.data.db.DownloadState

/**
 * Keeps the download queue going while the app is not on screen, and tells the user about it, as far
 * as the platform can. The queue itself (what is downloaded, in which order, from where it goes on)
 * stays [DownloadManager]'s. May be called from any thread.
 */
interface DownloadBackground {
    /** The app has started: from now on the platform may ask [queue] for something. Called once. */
    fun attach(queue: BackgroundQueue)

    /** What the queue is doing, at every change, or null when there is nothing left to do. */
    fun show(status: DownloadStatus?)

    /** Something of a download has arrived: told once for each connection that brings something. */
    fun progressed() = Unit

    /** A download has finished or failed. */
    fun ended(download: DownloadEnded)

    /** The user has just asked for a download: the moment to ask whether the app may notify, if it hasn't been settled. */
    fun askToNotify()
}

/** What the system, or the user through a notification, asks of the queue. */
interface BackgroundQueue {
    /** Held, nothing is transferred, and the running download goes back into the queue with what has arrived. */
    fun hold(held: Boolean)

    /** Cancels [itemId], or everything that is downloading or queued when it is null, as the app's own cancel button does. */
    fun cancel(itemId: String?)
}

/** For desktop, where downloads run for as long as the app does. */
object NoDownloadBackground : DownloadBackground {
    override fun attach(queue: BackgroundQueue) = Unit
    override fun show(status: DownloadStatus?) = Unit
    override fun ended(download: DownloadEnded) = Unit
    override fun askToNotify() = Unit
}

/** The queue as a notification shows it. */
data class DownloadStatus(
    /** The item that is downloading, or null while the server is still being asked what to download. */
    val itemId: String?,
    val title: String,
    /** The show, for an episode. */
    val series: String? = null,
    /** Whole percent, or null while the size isn't known. */
    val percent: Int? = null,
    /** How many more are queued behind it. */
    val waiting: Int = 0,
    val waitingForServer: Boolean = false,
) {
    /** The line under the title: `45% · 2 more waiting · Show`, the show last as its name may be cut off. */
    val text: String
        get() = listOfNotNull(
            when {
                waitingForServer -> DownloadManager.WAITING_FOR_SERVER
                percent != null -> "$percent%"
                else -> "Starting"
            },
            if (waiting > 0) "$waiting more waiting" else null,
            series,
        ).joinToString(" · ")
}

/** A download that has finished, or failed with [error]. */
data class DownloadEnded(val itemId: String, val title: String, val series: String?, val error: String?) {
    val headline: String get() = if (error == null) "Downloaded" else "Download failed"

    /** `S1:E2 · Two · Show`, and why it failed. */
    val text: String get() = listOfNotNull(title, series).joinToString(" · ") + if (error == null) "" else "\n$error"
}

/** An ended download that a notification of its own still shows. */
data class ShownEnded(val itemId: String, val failed: Boolean, val postedAt: Long)

/**
 * Which of the ended downloads [shown] make room for one more, so that at most [keep] are: the oldest first,
 * and those that failed only when no finished one is left.
 */
fun endedToDrop(shown: List<ShownEnded>, keep: Int = 8): List<String> =
    shown.sortedWith(compareBy({ it.failed }, { it.postedAt })).take((shown.size - keep + 1).coerceAtLeast(0)).map { it.itemId }

/**
 * What a user's [rows] amount to: the running download, or else the one that is next. Null when none is
 * running or queued, unless the server is just being asked for some ([requesting]).
 */
fun downloadStatus(rows: List<ActiveDownload>, requesting: Boolean): DownloadStatus? {
    val queued = rows.filter { it.state == DownloadState.Queued }.sortedWith(compareBy({ it.createdAt }, { it.sortKey }))
    val row = rows.firstOrNull { it.state == DownloadState.Downloading }
        ?: queued.firstOrNull { it.error == DownloadManager.WAITING_FOR_SERVER }
        ?: queued.firstOrNull()
        ?: return if (requesting) DownloadStatus(null, "Downloads") else null
    return DownloadStatus(
        itemId = row.itemId,
        title = notificationTitle(row.kind, row.sortKey, row.title),
        series = row.series,
        percent = if (row.expectedBytes > 0 && row.downloadedBytes > 0) (row.downloadedBytes * 100 / row.expectedBytes).toInt().coerceIn(0, 100) else null,
        waiting = queued.count { it.itemId != row.itemId },
        waitingForServer = row.state == DownloadState.Queued && row.error == DownloadManager.WAITING_FOR_SERVER,
    )
}

/** [row] as finished, or as failed with [error]. */
fun downloadEnded(row: DownloadEntity, error: String?) = DownloadEnded(row.itemId, notificationTitle(row.kind, row.sortKey, row.title), seriesName(row), error)

/** `S1:E2 · Two` for an episode with a number, or the title alone. */
private fun notificationTitle(kind: String, sortKey: Long, title: String): String =
    if (kind == "Episode" && sortKey > 0) "S${sortKey / 10_000}:E${sortKey % 10_000} · $title" else title

private fun seriesName(row: DownloadEntity): String? {
    if (row.kind != "Episode") return null
    return try {
        ApiJson.decodeFromString(StoredItem.serializer(), row.metadataJson).item.seriesName
    } catch (_: Exception) {
        null
    }
}
