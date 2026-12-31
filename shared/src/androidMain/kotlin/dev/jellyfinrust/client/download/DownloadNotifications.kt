package dev.jellyfinrust.client.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.app.NotificationCompat

/** What downloads show in the notifications: the running one's progress, and those that ended while the app was away. */
internal object DownloadNotifications {
    /** Not one of the playback's (1001, 1002 and 20938). */
    const val ID = 1101
    private const val CHANNEL = "downloads"

    /** The ended downloads are a group of their own, or Android would fold the running one and its buttons into theirs. */
    private const val ENDED = "ended"
    private const val ENDED_SUMMARY_ID = 1102

    /** Marks the notification of a failed download, for [endedToDrop]. */
    private const val FAILED = "dev.jellyfinrust.client.failed"

    private fun manager(context: Context) = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun builder(context: Context): NotificationCompat.Builder {
        // Low: it is there to look at, without a sound for every episode.
        manager(context).createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        val builder = NotificationCompat.Builder(context, CHANNEL).setOnlyAlertOnce(true)
        // A tap brings the app back as its launcher icon does.
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            builder.setContentIntent(PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        return builder
    }

    fun progress(context: Context, status: DownloadStatus): Notification {
        val builder = builder(context)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(status.title)
            .setContentText(status.text)
            .setProgress(100, status.percent ?: 0, status.percent == null)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true)
        status.itemId?.let { builder.addAction(0, "Cancel", cancelIntent(context, it)) }
        if (status.waiting > 0) builder.addAction(0, "Cancel all", cancelIntent(context, null))
        return builder.build()
    }

    /** The item is the intent's address, which makes the button of each its own: a late press never cancels the next one. */
    private fun cancelIntent(context: Context, itemId: String?): PendingIntent {
        val intent = Intent(context, DownloadCancelReceiver::class.java)
        if (itemId != null) intent.data = Uri.fromParts("download", itemId, null)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    fun update(context: Context, status: DownloadStatus) = manager(context).notify(ID, progress(context, status))

    fun cancel(context: Context) = manager(context).cancel(ID)

    fun ended(context: Context, download: DownloadEnded) {
        // Android drops what an app shows beyond 25 or 50 notifications, before Android 12 the running download's progress too.
        val shown = manager(context).activeNotifications.filter { it.id == ID && it.tag != null && it.tag != download.itemId }
            .map { ShownEnded(it.tag, it.notification.extras.getBoolean(FAILED), it.postTime) }
        endedToDrop(shown).forEach { manager(context).cancel(it, ID) }
        val summary = builder(context)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Downloads")
            .setGroup(ENDED)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .build()
        manager(context).notify(ENDED_SUMMARY_ID, summary)
        val notification = builder(context)
            .setGroup(ENDED)
            .setSmallIcon(if (download.error == null) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
            .setContentTitle(download.headline)
            .setContentText(download.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(download.text))
            .setAutoCancel(true)
            .addExtras(Bundle().apply { putBoolean(FAILED, download.error != null) })
            .build()
        manager(context).notify(download.itemId, ID, notification)
    }
}
