package dev.jellyfinrust.client.download

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackgroundKeeperTest {
    private val busy = DownloadStatus("m1", "Movie", percent = 10)
    private val noServer = busy.copy(waitingForServer = true)

    /** Android as the keeper sees it: it writes down what is asked, and lets the test tell what happens. */
    private class FakeSystem(override val byJob: Boolean, override var serverRests: Int = 0) : KeeperSystem {
        val asked = mutableListOf<String>()
        val shown = mutableListOf<DownloadStatus>()
        var scheduled = false

        /** When the job that was scheduled last is due, in minutes. */
        var dueIn = 0L

        /** Android 12 and 13 refuse the service to an app in the background. */
        var serviceAllowed = true
        private val timers = mutableListOf<Triple<Long, Any, () -> Unit>>()

        override fun scheduleJob(afterMs: Long) { asked += "schedule"; scheduled = true; dueIn = afterMs / 60_000 }
        override fun jobScheduled() = scheduled
        override fun cancelJob() { asked += "cancel job"; scheduled = false }
        override fun finishJob(again: Boolean) { asked += if (again) "finish, again later" else "finish"; scheduled = again }
        override fun startService(): Boolean { asked += "service"; return serviceAllowed }
        override fun stopService() { asked += "stop service" }
        override fun notify(status: DownloadStatus) { shown += status }
        override fun cancelNotification() = Unit
        override fun later(ms: Long, block: () -> Unit): () -> Unit {
            val timer = Triple(ms, Any(), block)
            timers += timer
            return { timers -= timer }
        }

        /** Lets every timer of up to [ms] run out. */
        fun pass(ms: Long) = timers.filter { it.first <= ms }.forEach { if (timers.remove(it)) it.third() }

        /** What was asked since the last look. */
        fun take() = asked.toList().also { asked.clear() }
    }

    private class FakeQueue : BackgroundQueue {
        var held = false
        val cancelled = mutableListOf<String?>()
        override fun hold(held: Boolean) { this.held = held }
        override fun cancel(itemId: String?) { cancelled += itemId }
    }

    private val queue = FakeQueue()

    private fun keeper(system: FakeSystem, onScreen: Boolean = true) = BackgroundKeeper(system).apply {
        attach(queue)
        visible(onScreen)
    }

    // --- Android 14 and later -------------------------------------------------------------------

    @Test
    fun theJobIsScheduledOnceWhileTheAppIsOnScreenAndEndsWithTheQueue() {
        val system = FakeSystem(byJob = true)
        val keeper = keeper(system)
        keeper.show(null)
        system.take()
        keeper.show(DownloadStatus(null, "Downloads"))
        keeper.show(busy)
        assertEquals(listOf("schedule"), system.take()) // scheduling it again would stop it
        assertTrue(keeper.jobStarted())
        keeper.show(busy.copy(percent = 11))
        assertEquals(listOf(busy, busy.copy(percent = 11)), system.shown)
        keeper.show(null)
        assertEquals(listOf("finish", "cancel job"), system.take())
    }

    @Test
    fun anAppThatIsOpenedSchedulesAJobAnewThatWaitsAfterFailures() {
        val system = FakeSystem(byJob = true).apply { scheduled = true } // from an earlier run of the app, due in hours
        val keeper = keeper(system)
        keeper.show(busy)
        assertEquals(listOf("schedule"), system.take())
        keeper.show(busy.copy(percent = 11))
        assertEquals(emptyList(), system.take())
    }

    @Test
    fun offScreenNothingIsScheduledUntilTheAppIsBack() {
        val system = FakeSystem(byJob = true)
        val keeper = keeper(system, onScreen = false)
        keeper.show(busy)
        assertEquals(emptyList(), system.take())
        keeper.visible(true)
        assertEquals(listOf("schedule"), system.take())
    }

    @Test
    fun aStoppedJobHoldsTheQueueOnlyWhileTheAppIsAwayAndRunsAgain() {
        val system = FakeSystem(byJob = true)
        val keeper = keeper(system)
        keeper.show(busy)
        keeper.jobStarted()
        assertTrue(keeper.jobStopped())
        assertFalse(queue.held) // on screen it goes on without the job
        keeper.jobStarted()
        keeper.visible(false)
        assertTrue(keeper.jobStopped())
        assertTrue(queue.held)
        keeper.jobStarted()
        assertFalse(queue.held)
        keeper.jobStopped()
        keeper.visible(true)
        assertFalse(queue.held)
    }

    @Test
    fun aServerThatStaysAwayEndsTheJobForLaterButOnlyInTheBackground() {
        val system = FakeSystem(byJob = true)
        val keeper = keeper(system)
        keeper.show(busy)
        keeper.jobStarted()
        keeper.show(noServer)
        system.take()
        system.pass(BackgroundKeeper.SERVER_WAIT_MS)
        assertEquals(emptyList(), system.take())

        keeper.visible(false)
        keeper.show(busy) // it answered in time
        system.pass(BackgroundKeeper.SERVER_WAIT_MS)
        assertFalse(queue.held)
        keeper.show(noServer)
        system.pass(BackgroundKeeper.SERVER_WAIT_MS)
        assertEquals(listOf("finish, again later"), system.take())
        assertTrue(queue.held)
        keeper.jobStarted()
        assertFalse(queue.held)
    }

    @Test
    fun anAppStartedForTheJobEndsItWhenThereIsNothingToDoOrNoQueueComes() {
        val system = FakeSystem(byJob = true)
        val fresh = BackgroundKeeper(system)
        assertTrue(fresh.jobStarted()) // the app is still opening its database
        assertEquals("Downloads", system.shown.single().title)
        fresh.attach(queue)
        fresh.show(null)
        assertEquals(listOf("finish", "cancel job"), system.take())
        assertFalse(fresh.jobStarted())

        val broken = BackgroundKeeper(system)
        broken.jobStarted()
        system.pass(BackgroundKeeper.START_WAIT_MS)
        assertEquals(listOf("finish", "cancel job"), system.take())
    }

    @Test
    fun aCancelPressedBeforeTheQueueIsThereIsNotLost() {
        val keeper = BackgroundKeeper(FakeSystem(byJob = true))
        keeper.cancel("m1")
        keeper.cancel(null)
        keeper.attach(queue)
        assertEquals(listOf("m1", null), queue.cancelled)
    }

    // --- Before Android 14 ----------------------------------------------------------------------

    @Test
    fun theServiceIsAskedForOnceWithTheBackupJobAndStopsWithTheQueue() {
        val system = FakeSystem(byJob = false)
        val keeper = keeper(system)
        keeper.show(busy)
        keeper.show(busy.copy(percent = 11))
        assertEquals(listOf("schedule", "service"), system.take())
        keeper.serviceStarted()
        keeper.visible(false)
        keeper.show(busy.copy(percent = 12))
        assertEquals(1, system.shown.size)
        keeper.show(null)
        assertEquals(listOf("stop service", "cancel job"), system.take())
    }

    @Test
    fun aQueueThatEndsBeforeTheServiceIsThereStopsItOnArrival() {
        val system = FakeSystem(byJob = false)
        val keeper = keeper(system)
        keeper.show(busy)
        keeper.show(null)
        system.take()
        keeper.serviceStarted()
        assertEquals(listOf("stop service", "cancel job"), system.take())
    }

    @Test
    fun theBackupJobIsOnlyPutOffWhileTheAppIsThere() {
        val system = FakeSystem(byJob = false)
        val keeper = keeper(system)
        keeper.show(busy)
        keeper.serviceStarted()
        keeper.visible(false)
        system.take()
        assertFalse(keeper.jobStarted())
        assertEquals(emptyList(), system.take()) // not at once: that would stop the job that is just ending
        system.pass(1_000)
        assertEquals(listOf("schedule"), system.take())
    }

    @Test
    fun whereTheServiceMayNotStartTheBackupJobItselfCarriesTheDownload() {
        val system = FakeSystem(byJob = false).apply { serviceAllowed = false }
        val keeper = BackgroundKeeper(system)
        assertTrue(keeper.jobStarted())
        keeper.attach(queue)
        keeper.visible(false)
        keeper.show(busy)
        system.pass(1_000)
        assertEquals(listOf("service"), system.take()) // and no new schedule, which would stop the running job
        assertFalse(queue.held)
        assertTrue(keeper.jobStopped()) // its time is up: Android runs it again
        assertTrue(queue.held)
        keeper.jobStarted()
        assertFalse(queue.held)
    }

    @Test
    fun aServiceThatIsThereBeforeTheQueueKeepsTheBackupJob() {
        val system = FakeSystem(byJob = false)
        val keeper = BackgroundKeeper(system)
        keeper.jobStarted()
        keeper.serviceStarted() // the database is still being opened
        system.take()
        system.pass(1_000)
        assertEquals(listOf("schedule"), system.take())
        keeper.attach(queue)
        keeper.show(null) // there was nothing to do after all
        assertEquals(listOf("stop service", "cancel job"), system.take())
    }

    @Test
    fun aServiceOfAnAppWithoutAQueueIsStopped() {
        val system = FakeSystem(byJob = false)
        val keeper = BackgroundKeeper(system)
        keeper.jobStarted()
        keeper.serviceStarted()
        system.pass(1_000)
        system.take()
        system.pass(BackgroundKeeper.START_WAIT_MS)
        assertEquals(listOf("stop service", "cancel job"), system.take())
    }

    @Test
    fun openingTheAppLetsTheServiceTakeOverFromTheJobWithoutStoppingIt() {
        val system = FakeSystem(byJob = false).apply { serviceAllowed = false }
        val keeper = BackgroundKeeper(system)
        keeper.jobStarted()
        keeper.attach(queue)
        keeper.visible(false)
        keeper.show(busy)
        system.take()
        system.serviceAllowed = true
        keeper.visible(true)
        assertEquals(listOf("service"), system.take())
        keeper.serviceStarted()
        assertEquals(listOf("finish"), system.take())
    }

    @Test
    fun aServiceThatArrivesAfterItsJobWasStoppedLetsTheQueueGo() {
        val system = FakeSystem(byJob = false)
        val keeper = BackgroundKeeper(system)
        keeper.jobStarted()
        keeper.attach(queue)
        keeper.show(busy)
        keeper.jobStopped()
        assertTrue(queue.held)
        keeper.serviceStarted()
        assertFalse(queue.held)
    }

    @Test
    fun whereItMayTheServiceTakesOverFromTheBackupJob() {
        val system = FakeSystem(byJob = false)
        val keeper = BackgroundKeeper(system)
        keeper.jobStarted()
        keeper.attach(queue)
        keeper.show(busy)
        keeper.serviceStarted()
        assertEquals(listOf("service", "finish"), system.take())
        system.pass(1_000)
        assertEquals(listOf("schedule"), system.take())
    }

    @Test
    fun aServerThatStaysAwayEndsTheServiceAndLeavesTheBackupJob() {
        val system = FakeSystem(byJob = false)
        val keeper = keeper(system)
        keeper.show(busy)
        keeper.serviceStarted()
        keeper.visible(false)
        keeper.show(noServer)
        system.take()
        system.pass(BackgroundKeeper.SERVER_WAIT_MS)
        assertEquals(listOf("stop service", "schedule"), system.take())
        assertTrue(queue.held)
        assertTrue(keeper.jobStarted())
        assertFalse(queue.held)
    }

    /** One attempt of the backup job in the background, with a server that stays away: it ends in a rest. */
    private fun BackgroundKeeper.tryInVain(system: FakeSystem) {
        assertTrue(jobStarted())
        serviceStarted()
        show(busy) // the queue was let go, and tries
        system.pass(1_000)
        assertEquals(10, system.dueIn) // should the app be ended now, it is started again soon
        show(noServer)
        system.pass(BackgroundKeeper.SERVER_WAIT_MS)
        assertTrue(queue.held)
    }

    @Test
    fun eachRestForAServerThatStaysAwayIsLongerUpToAFewHours() {
        val system = FakeSystem(byJob = false)
        val keeper = keeper(system, onScreen = false)
        val rests = List(25) {
            keeper.tryInVain(system)
            system.dueIn
        }
        assertEquals(listOf(10L, 20L, 30L, 40L), rests.take(4))
        assertEquals(List(8) { 180L }, rests.takeLast(8))
        assertEquals(rests.sorted(), rests)
    }

    @Test
    fun theRestsGrowOnInAnAppThatWasEndedBetweenTheJobs() {
        var kept = 0
        val rests = List(3) {
            val system = FakeSystem(byJob = false, serverRests = kept)
            keeper(system, onScreen = false).tryInVain(system)
            kept = system.serverRests
            system.dueIn
        }
        assertEquals(listOf(10L, 20L, 30L), rests)
    }

    @Test
    fun whereTheServiceMayNotStartTheRestsGrowToo() {
        val system = FakeSystem(byJob = false).apply { serviceAllowed = false }
        val keeper = keeper(system, onScreen = false)
        val rests = List(3) {
            keeper.jobStarted()
            keeper.show(noServer)
            system.pass(BackgroundKeeper.SERVER_WAIT_MS)
            system.dueIn
        }
        assertEquals(listOf(10L, 20L, 30L), rests)
    }

    @Test
    fun aDownloadThatMovesOnMakesTheNextRestShortAgain() {
        val system = FakeSystem(byJob = false, serverRests = 5)
        val keeper = keeper(system, onScreen = false)
        keeper.jobStarted()
        keeper.serviceStarted()
        keeper.show(busy)
        assertEquals(5, system.serverRests) // it only tries so far
        keeper.progressed()
        keeper.show(noServer)
        system.pass(BackgroundKeeper.SERVER_WAIT_MS)
        assertEquals(10, system.dueIn)
    }

    @Test
    fun openingTheAppEndsALongRestAndMakesTheNextOneShortAgain() {
        val system = FakeSystem(byJob = false, serverRests = 5)
        val keeper = keeper(system, onScreen = false)
        keeper.tryInVain(system)
        assertEquals(60, system.dueIn)
        keeper.visible(true)
        assertFalse(queue.held)
        assertEquals(10, system.dueIn)
        keeper.visible(false)
        keeper.serviceStarted()
        keeper.show(noServer)
        system.pass(BackgroundKeeper.SERVER_WAIT_MS)
        assertEquals(10, system.dueIn)
    }

    @Test
    fun androidCountsTheRestsItselfWhereItsJobBacksOff() {
        val system = FakeSystem(byJob = true)
        val keeper = keeper(system)
        keeper.show(busy)
        keeper.jobStarted()
        keeper.visible(false)
        keeper.show(noServer)
        system.take()
        system.pass(BackgroundKeeper.SERVER_WAIT_MS)
        assertEquals(listOf("finish, again later"), system.take())
        assertEquals(0, system.serverRests)
    }

    @Test
    fun aBackupJobAboutToBePutOffDoesntCutALongRestShort() {
        val system = FakeSystem(byJob = false, serverRests = 5)
        val keeper = keeper(system, onScreen = false)
        keeper.show(busy)
        keeper.serviceStarted()
        keeper.show(noServer)
        assertFalse(keeper.jobStarted()) // the backup job comes just before the rest
        system.pass(BackgroundKeeper.SERVER_WAIT_MS)
        assertEquals(60, system.dueIn)
    }
}
