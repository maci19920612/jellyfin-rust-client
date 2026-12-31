package dev.jellyfinrust.client.download

/** What [BackgroundKeeper] has Android do. */
interface KeeperSystem {
    /** Whether the job itself is made for long downloads (Android 14 and later); else a foreground service carries them. */
    val byJob: Boolean

    /** Schedules the job, in place of the one there is: a running one would be stopped by it. Without [byJob] it is due [afterMs] from now. */
    fun scheduleJob(afterMs: Long)

    /** Whether the job is scheduled or running. */
    fun jobScheduled(): Boolean

    /**
     * Without [byJob]: how often in a row the queue was let go for a server that didn't answer. Only [BackgroundKeeper]
     * changes it; it is kept for the next run of the app, which may be ended between two jobs.
     */
    var serverRests: Int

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
 *   where Android doesn't allow that from the background (12 and 13), for as long as the job may run. After
 *   a server that didn't answer the job is due later each time ([restDelay]), as it wakes the phone up.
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

    /** Calls off [scheduleSoon]. */
    private var soon: (() -> Unit)? = null

    /** The app has its queue. */
    fun attach(queue: BackgroundQueue) {
        this.queue = queue
        earlyCancels.forEach(queue::cancel)
        earlyCancels.clear()
    }

    /** The app came on screen or left it. */
    fun visible(onScreen: Boolean) {
        visible = onScreen
        if (onScreen) forgetRests()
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

    /** Something of a download has arrived from the server. */
    fun progressed() = forgetRests()

    /** The server is there again, or the user is: the next rest is a short one. */
    private fun forgetRests() {
        if (!system.byJob && system.serverRests != 0) system.serverRests = 0
    }

    /** [itemId] is null for all of them. */
    fun cancel(itemId: String?) {
        queue?.cancel(itemId) ?: earlyCancels.add(itemId)
    }

    private fun begin() {
        if (system.byJob) {
            system.scheduleJob(BACKUP_MS)
        } else {
            if (serviceAsked) return
            if (!jobRuns) system.scheduleJob(BACKUP_MS) // else it would be stopped, and is scheduled when the service takes over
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
        soon?.invoke()
        soon = system.later(1_000) {
            soon = null
            if ((!known || status != null) && !jobRuns) system.scheduleJob(BACKUP_MS)
        }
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

    /** The job tries again later, at growing intervals: Android's own on Android 14 and later, before that [restDelay]. */
    private fun restForServer() {
        serverWait = null
        queue?.hold(true)
        endJob(again = true)
        endService()
        soon?.invoke() // it would put the job back to ten minutes
        soon = null
        if (!system.byJob) {
            val rests = system.serverRests + 1
            system.serverRests = rests
            system.scheduleJob(restDelay(rests))
        }
        system.cancelNotification()
    }

    companion object {
        /** How long the app stays awake in the background for a server that doesn't answer. */
        const val SERVER_WAIT_MS = 2 * 60_000L

        /** The backup job's delay: the longest a queue stands still after the app was ended, before Android 14. */
        const val BACKUP_MS = 10 * 60_000L

        /** The longest rest: a server that was away for a night is found again in the morning. */
        const val MAX_REST_MS = 3 * 60 * 60_000L

        /** How long the queue rests the [rests]th time in a row that the server didn't answer: 10, 20, 30 minutes and so on. */
        fun restDelay(rests: Int): Long = (rests * BACKUP_MS).coerceIn(BACKUP_MS, MAX_REST_MS)

        /** By then an app that was started for the job knows its queue, or never will (it can't open its database). */
        const val START_WAIT_MS = 30_000L
    }
}
