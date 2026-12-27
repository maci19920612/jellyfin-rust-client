package dev.jellyfinrust.client.download

/** What [BackgroundKeeper] has Android do. */
interface KeeperSystem {
    /** Whether the job itself is made for long downloads (Android 14 and later); else a foreground service carries them. */
    val byJob: Boolean

    /** Schedules the job, in place of the one there is: a running one would be stopped by it. Without [byJob] it is due in ten minutes. */
    fun scheduleJob()

    /** Whether the job is scheduled or running. */
    fun jobScheduled(): Boolean

    fun cancelJob()

    /** The running job is done, and is to run [again] later if so. */
    fun finishJob(again: Boolean)

    /** Asks for the foreground service; false when Android doesn't allow it now. It answers with [BackgroundKeeper.serviceStarted]. */
    fun startService(): Boolean

    fun stopService()

    /** Shows [status] in the notification of the job or service that runs. */
    fun notify(status: DownloadStatus)

    /** Takes the notification away, where the job or service doesn't do so with its end. */
    fun cancelNotification()

    /** Runs [block] after [ms]; the answer calls it off. */
    fun later(ms: Long, block: () -> Unit): () -> Unit
}

/**
 * Has Android keep the app running, awake and on the network while there is something to download, and
 * start it again if it was ended meanwhile. The transfer itself is [DownloadManager]'s, in the app.
 *
 * - Android 14 and later: a user-initiated data transfer job. It has no time limit to speak of, and
 *   Android starts it again after it, or the app, was stopped. It can only be scheduled while the app is
 *   on screen.
 * - Before that: a foreground service, and a job that is due in ten minutes, over and over: if the app is
 *   still there it does nothing, else it starts the app, which goes on downloading, in the service again or,
 *   where Android doesn't allow that from the background (12 and 13), for as long as the job may run.
 *
 * When Android takes the time back while the app is not on screen (the network is gone, say), the queue is
 * held until the job runs again or the app is opened. One thread calls everything here.
 */
class BackgroundKeeper(private val system: KeeperSystem) {
    private var queue: BackgroundQueue? = null

    /** Cancels that were pressed before the app had its queue. */
    private val earlyCancels = mutableListOf<String?>()

    var status: DownloadStatus? = null
        private set

    /** [status] is the queue's word, not only what is there before it is loaded. */
    private var known = false
    private var visible = false
    private var jobRuns = false
    private var serviceRuns = false

    /** A start of the service is on its way. */
    private var serviceAsked = false

    /** Calls off [restForServer], while the server doesn't answer. */
    private var serverWait: (() -> Unit)? = null

    /** The app has its queue. */
    fun attach(queue: BackgroundQueue) {
        this.queue = queue
        earlyCancels.forEach(queue::cancel)
        earlyCancels.clear()
    }

    /** The app came on screen or left it. */
    fun visible(onScreen: Boolean) {
        visible = onScreen
        if (onScreen) {
            queue?.hold(false)
            // Now it may be scheduled, also anew: one that waits for its turn after some failures runs at once.
            // Before Android 14 the service, which may start now, also takes over from a job that carries the download.
            if (status != null && !serviceRuns && !(system.byJob && jobRuns)) begin()
        }
        watchServerWait()
    }

    fun show(status: DownloadStatus?) {
        this.status = status
        // The first word of an app that was just opened: a job from before it may be waiting for hours after failures.
        val first = !known
        known = true
        when {
            status == null -> end()
            jobRuns || serviceRuns -> system.notify(status)
            visible && (first || !system.byJob || !system.jobScheduled()) -> begin()
        }
        watchServerWait()
    }

    /** [itemId] is null for all of them. */
    fun cancel(itemId: String?) {
        queue?.cancel(itemId) ?: earlyCancels.add(itemId)
    }

    private fun begin() {
        if (system.byJob) {
            system.scheduleJob()
        } else {
            if (serviceAsked) return
            if (!jobRuns) system.scheduleJob() // else it would be stopped, and is scheduled when the service takes over
            serviceAsked = system.startService()
        }
    }

    /** There is nothing left to do. */
    private fun end() {
        endJob(again = false)
        endService()
        system.cancelJob()
        system.cancelNotification()
    }

    private fun endJob(again: Boolean) {
        if (!jobRuns) return
        jobRuns = false
        system.finishJob(again)
    }

    private fun endService() {
        if (!serviceRuns) return
        serviceRuns = false
        system.stopService()
    }

    /** Android has started the job, maybe with the app. Answers whether it goes on after this. */
    fun jobStarted(): Boolean {
        if (known && status == null) return false
        if (!system.byJob && (serviceRuns || visible)) {
            // The app is there and needs no help.
            scheduleSoon()
            return false
        }
        jobRuns = true
        system.notify(status ?: DownloadStatus(null, "Downloads"))
        queue?.hold(false)
        // The job isn't scheduled again here: that would stop it, and where the service may not start it is all there is.
        if (!system.byJob && !serviceAsked) serviceAsked = system.startService()
        if (!known) system.later(START_WAIT_MS) { if (!known) end() }
        watchServerWait()
        return true
    }

    /** Android takes the job's time back. Answers whether it should run again when it can. */
    fun jobStopped(): Boolean {
        jobRuns = false
        if (!serviceRuns) {
            system.cancelNotification()
            if (!visible) queue?.hold(true)
        }
        watchServerWait()
        return !known || status != null
    }

    /** The service runs, in the foreground. */
    fun serviceStarted() {
        serviceAsked = false
        serviceRuns = true
        if (known && status == null) return end()
        queue?.hold(false) // the job that asked for the service may have been stopped meanwhile
        if (jobRuns) { // it takes over from the job that started the app
            endJob(again = false)
            scheduleSoon()
        }
    }

    fun serviceGone() {
        serviceRuns = false
        serviceAsked = false
    }

    /** The backup job, once the one that runs now has ended. Also for an app that doesn't know its queue yet: [end] cancels it. */
    private fun scheduleSoon() {
        system.later(1_000) { if ((!known || status != null) && !jobRuns) system.scheduleJob() }
    }

    /** In the background, a server that doesn't answer must not keep the phone awake for hours. */
    private fun watchServerWait() {
        val waits = status?.waitingForServer == true && !visible && (jobRuns || serviceRuns)
        if (!waits) {
            serverWait?.invoke()
            serverWait = null
        } else if (serverWait == null) {
            serverWait = system.later(SERVER_WAIT_MS) { restForServer() }
        }
    }

    /** The job tries again later: on Android 14 and later at growing intervals, before that in ten minutes. */
    private fun restForServer() {
        serverWait = null
        queue?.hold(true)
        endJob(again = true)
        endService()
        if (!system.byJob) system.scheduleJob()
        system.cancelNotification()
    }

    companion object {
        /** How long the app stays awake in the background for a server that doesn't answer. */
        const val SERVER_WAIT_MS = 2 * 60_000L

        /** By then an app that was started for the job knows its queue, or never will (it can't open its database). */
        const val START_WAIT_MS = 30_000L
    }
}
