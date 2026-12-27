package dev.jellyfinrust.client.download

import android.app.Service
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat

/**
 * The time Android gives the app to download in ([BackgroundKeeper]). If the app wasn't running, Android has
 * started it for this, and the application makes the queue, which goes on by itself.
 */
class DownloadJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean = DownloadKeeper.jobStarted(this, params)
    override fun onStopJob(params: JobParameters): Boolean = DownloadKeeper.jobStopped(this, params)
}

/** Keeps the app downloading in the background before Android 14, which has a job for it ([BackgroundKeeper]). */
class DownloadService : Service() {
    private var lastStartId = 0

    /** A foreground service keeps the app alive, but not the phone awake once the screen is off. */
    private val awake by lazy {
        (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jellyfinrust:download")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val status = DownloadKeeper.status ?: DownloadStatus(null, "Downloads")
        ServiceCompat.startForeground(this, DownloadNotifications.ID, DownloadNotifications.progress(this, status), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (!awake.isHeld) awake.acquire()
        DownloadKeeper.serviceStarted(this)
        return START_NOT_STICKY // the backup job starts the app again, which works from the background too
    }

    /** Not while another start is on its way, which then finds out in [onStartCommand] whether it is still needed. */
    fun finish() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (awake.isHeld) awake.release()
        stopSelfResult(lastStartId)
    }

    override fun onDestroy() {
        if (awake.isHeld) awake.release()
        DownloadKeeper.serviceGone(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

/** The notification's Cancel buttons. */
class DownloadCancelReceiver : BroadcastReceiver() {
    /** The address is the item's, or none for all of them (see [DownloadNotifications]). */
    override fun onReceive(context: Context, intent: Intent) = DownloadKeeper.cancel(intent.data?.schemeSpecificPart)
}
