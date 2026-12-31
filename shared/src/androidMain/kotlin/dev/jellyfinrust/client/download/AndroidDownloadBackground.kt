package dev.jellyfinrust.client.download

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import dev.jellyfinrust.client.platform.AppVisibility

/** Downloads that go on with the app in the background and the screen locked, and their notification: see [BackgroundKeeper]. */
class AndroidDownloadBackground(
    context: Context,
    private val visibility: AppVisibility,
    /** The activity on screen, to ask from whether the app may notify. */
    private val activity: () -> Activity?,
) : DownloadBackground {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    override fun attach(queue: BackgroundQueue) {
        main.post { DownloadKeeper.attach(app, visibility, queue) }
    }

    override fun show(status: DownloadStatus?) {
        main.post { DownloadKeeper.show(app, status) }
    }

    override fun progressed() {
        main.post { DownloadKeeper.progressed(app) }
    }

    /** On screen, the app shows it itself. */
    override fun ended(download: DownloadEnded) {
        main.post { if (!visibility.visible) DownloadNotifications.ended(app, download) }
    }

    /**
     * Android 13 and later show no notification the user hasn't allowed; downloads run without one too.
     * Asked again only until the user has answered: from then on it is a matter of the system's settings.
     */
    override fun askToNotify() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        main.post {
            val on = activity() ?: return@post
            val permission = Manifest.permission.POST_NOTIFICATIONS
            if (on.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return@post
            if (!on.shouldShowRequestPermissionRationale(permission)) on.requestPermissions(arrayOf(permission), 0)
        }
    }
}

/** [BackgroundKeeper] with Android's job scheduler and service behind it. One for the process, on the main thread. */
internal object DownloadKeeper : KeeperSystem {
    private const val TAG = "Downloads"
    private const val JOB_ID = 1

    private const val BACKOFF_MS = 60_000L
    private const val SERVER_RESTS = "serverRests"

    override val byJob = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    private class RunningJob(val service: DownloadJobService, val params: JobParameters)

    private val main = Handler(Looper.getMainLooper())
    private val keeper = BackgroundKeeper(this)

    /** Set by whoever comes first: the app with its queue, or a job or service. */
    private lateinit var app: Context
    private var job: RunningJob? = null
    private var service: DownloadService? = null

    val status: DownloadStatus? get() = keeper.status

    fun attach(context: Context, visibility: AppVisibility, queue: BackgroundQueue) {
        app = context.applicationContext
        keeper.attach(queue)
        visibility.observe(keeper::visible)
    }

    fun show(context: Context, status: DownloadStatus?) {
        app = context.applicationContext
        keeper.show(status)
    }

    fun progressed(context: Context) {
        app = context.applicationContext
        keeper.progressed()
    }

    fun cancel(itemId: String?) = keeper.cancel(itemId)

    // --- What Android tells ---------------------------------------------------------------------

    fun jobStarted(jobService: DownloadJobService, params: JobParameters): Boolean {
        app = jobService.applicationContext
        job = RunningJob(jobService, params)
        return keeper.jobStarted().also { if (!it) job = null }
    }

    fun jobStopped(jobService: DownloadJobService, params: JobParameters): Boolean {
        val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) params.stopReason else null
        Log.i(TAG, "Android stopped the download job, reason $reason")
        // Of a job that another has taken the place of already, nothing is left to stop.
        val running = job
        if (running != null && running.service !== jobService) return false
        job = null
        return keeper.jobStopped()
    }

    fun serviceStarted(started: DownloadService) {
        app = started.applicationContext
        service = started
        keeper.serviceStarted()
    }

    fun serviceGone(gone: DownloadService) {
        if (service !== gone) return
        service = null
        keeper.serviceGone()
    }

    // --- What Android does ----------------------------------------------------------------------

    private val scheduler get() = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler

    override fun scheduleJob(afterMs: Long) {
        val builder = JobInfo.Builder(JOB_ID, ComponentName(app, DownloadJobService::class.java))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Any network, not one that Android has seen the internet through: the server may be at home, on a network without it.
            builder.setRequiredNetwork(NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build())
        } else {
            builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) builder.setUserInitiated(true) else builder.setMinimumLatency(afterMs)
        // After a failure (a server that doesn't answer) again in 1, 2, 3 minutes and so on. Doubled each time, as Android does by
        // itself, a server that was away for an evening would be waited for until the next day.
        builder.setBackoffCriteria(BACKOFF_MS, JobInfo.BACKOFF_POLICY_LINEAR)
        if (scheduler.schedule(builder.build()) != JobScheduler.RESULT_SUCCESS) {
            // The app has just left the screen. Its downloads go on for as long as it runs, and when it is opened again.
            Log.w(TAG, "Android doesn't take the download job now")
        }
    }

    override fun jobScheduled(): Boolean = scheduler.getPendingJob(JOB_ID) != null

    private val kept get() = app.getSharedPreferences("downloads", Context.MODE_PRIVATE)

    override var serverRests: Int
        get() = kept.getInt(SERVER_RESTS, 0)
        set(value) = kept.edit().putInt(SERVER_RESTS, value).apply()

    override fun cancelJob() = scheduler.cancel(JOB_ID)

    override fun finishJob(again: Boolean) {
        val running = job ?: return
        job = null
        running.service.jobFinished(running.params, again)
    }

    override fun startService(): Boolean = try {
        ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        true
    } catch (e: IllegalStateException) {
        Log.i(TAG, "The download service can't be started from the background: $e")
        false
    }

    override fun stopService() {
        service?.finish()
        service = null
    }

    override fun notify(status: DownloadStatus) {
        val running = job
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && running != null) {
            running.service.setNotification(running.params, DownloadNotifications.ID, DownloadNotifications.progress(app, status), JobService.JOB_END_NOTIFICATION_POLICY_REMOVE)
        } else {
            DownloadNotifications.update(app, status)
        }
    }

    override fun cancelNotification() = DownloadNotifications.cancel(app)

    override fun later(ms: Long, block: () -> Unit): () -> Unit {
        val run = Runnable(block)
        main.postDelayed(run, ms)
        return { main.removeCallbacks(run) }
    }
}
