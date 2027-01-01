package dev.jellyfinrust.client

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.jellyfinrust.client.api.ApiException
import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.authorizationHeader
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.data.Connectivity
import dev.jellyfinrust.client.data.SidebarLibraries
import dev.jellyfinrust.client.data.isUnderServer
import dev.jellyfinrust.client.data.LibraryCache
import dev.jellyfinrust.client.data.LibraryRepository
import dev.jellyfinrust.client.data.LibrarySync
import dev.jellyfinrust.client.data.SessionRepository
import dev.jellyfinrust.client.data.changesFrom
import dev.jellyfinrust.client.data.credentials
import dev.jellyfinrust.client.data.db.AppDatabase
import dev.jellyfinrust.client.data.db.KeyValueEntity
import dev.jellyfinrust.client.download.BackgroundQueue
import dev.jellyfinrust.client.download.DownloadAssets
import dev.jellyfinrust.client.download.DownloadManager
import dev.jellyfinrust.client.download.NoDownloadBackground
import dev.jellyfinrust.client.platform.PlatformServices
import dev.jellyfinrust.client.playback.PlaybackTransfer
import dev.jellyfinrust.client.playback.SESSIONS_START
import dev.jellyfinrust.client.playback.TakenOverNotice
import dev.jellyfinrust.client.playback.sessionsMessage
import dev.jellyfinrust.client.playback.ReportQueue
import dev.jellyfinrust.client.playback.StreamingBitrate
import dev.jellyfinrust.client.playback.SubtitlePrefsStore
import dev.jellyfinrust.client.playback.WatchStateChanges
import dev.jellyfinrust.client.settings.SettingsStore
import dev.jellyfinrust.client.settings.isBatterySaverActive
import dev.jellyfinrust.client.storage.freeBytes
import dev.jellyfinrust.client.ui.images.imageHttpClient
import dev.jellyfinrust.client.ui.navigation.Navigator
import dev.jellyfinrust.client.ui.navigation.Route
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.io.files.SystemFileSystem
import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** The outcome of starting the app. */
sealed interface Startup {
    data class Ready(val graph: AppGraph) : Startup
    /** [dataFolder] is null when the platform couldn't even say where its data lives. */
    data class Failed(val dataFolder: String?, val reason: String) : Startup
}

/**
 * How long the server calls that a sign-out or the app's exit waits for may take, and the waits sized from them. The
 * defaults are the app's; tests shorten them to see the same order in less time.
 */
data class ServerTimeouts(
    /** The longest one playback report may take. */
    val reportMs: Long = JellyfinApi.REPORT_TIMEOUT_MS,
    /** The longest a sign-out's server call may take. */
    val logoutMs: Long = JellyfinApi.LOGOUT_TIMEOUT_MS,
    val marginMs: Long = 1_000L,
) {
    /** For the playback reports still on their way: the stop report may wait behind one in flight, each up to its own timeout. */
    val reportsWaitMs: Long get() = 2 * reportMs + marginMs

    /** For pending work at exit: a sign-out's report wait and logout, with a margin. */
    val exitWaitMs: Long get() = reportsWaitMs + logoutMs + marginMs
}

/** Builds and holds the app's long-lived objects. Create it with [AppGraph.create]. */
class AppGraph private constructor(
    val platform: PlatformServices,
    val scope: CoroutineScope,
    val database: AppDatabase,
    val clientInfo: ClientInfo,
    val http: HttpClient,
    val timeouts: ServerTimeouts,
) {
    val sessionRepository: SessionRepository
    val api: JellyfinApi
    val connectivity: Connectivity
    val libraryRepository: LibraryRepository
    val sidebarLibraries: SidebarLibraries
    val downloadManager: DownloadManager

    /** The web's subtitle preferences, stored for playback to read without the network. */
    val subtitlePrefs: SubtitlePrefsStore

    /** What the connection streams at most, measured once in a while (not before every play). */
    val streamingBitrate: StreamingBitrate

    /** The items the device failed to decode as they are; they play as a transcode for the rest of the run. */
    val decodeFailures: MutableSet<String> = HashSet()

    /** For images: adds the auth header to requests for the session's server, and only those. */
    val imageHttp: HttpClient = imageHttpClient(http) { url ->
        sessionRepository.session.value
            ?.takeIf { isUnderServer(url, it.serverUrl) }
            ?.let { authorizationHeader(clientInfo, it.token) }
    }

    init {
        lateinit var sessions: SessionRepository
        api = JellyfinApi(
            http, clientInfo, onUnauthorized = { sessions.onUnauthorized(it.token) },
            reportTimeoutMs = timeouts.reportMs, logoutTimeoutMs = timeouts.logoutMs,
        ) {
            sessions.session.value?.credentials()
        }
        sessions = SessionRepository(database.sessionDao(), api)
        sessionRepository = sessions
        val probe: suspend () -> Boolean? = probe@{
            val session = sessions.session.value ?: return@probe null // signed out: nothing to check
            try {
                api.publicInfo(session.serverUrl)
                true
            } catch (_: ApiException) {
                false
            }
        }
        connectivity = Connectivity(scope, probe, appVisible = platform.appVisible)
        val libraryCache = LibraryCache(database.cachedResponseDao(), owner = { sessions.session.value?.let { it.serverId to it.userId } })
        libraryRepository = LibraryRepository(api, connectivity, libraryCache, sessionKey = { sessions.session.value?.token })
        sidebarLibraries = SidebarLibraries(
            source = { libraryRepository.libraries() },
            token = sessions.session.map { it?.token },
            connection = connectivity.state,
        )
        subtitlePrefs = SubtitlePrefsStore(database.keyValueDao()) { api.subtitlePrefs() }
        val clock = kotlin.time.TimeSource.Monotonic.markNow()
        streamingBitrate = StreamingBitrate(download = { api.bitrateTestDownload(it) }, now = { clock.elapsedNow().inWholeMilliseconds }, scope = scope)
        downloadManager = DownloadManager(
            scope = scope,
            dao = database.downloadDao(),
            containers = database.offlineContainerDao(),
            api = api,
            transfer = platform.fileTransfer(http),
            assets = DownloadAssets(http, platform.dirs, clientInfo),
            dirs = platform.dirs,
            fs = SystemFileSystem,
            freeBytes = ::freeBytes,
            session = sessions.session,
            clientInfo = clientInfo,
            clock = { Clock.System.now().toEpochMilliseconds() },
            onUnauthorized = { token -> sessions.onUnauthorized(token) },
            waitForServer = {
                // Reachable, or signed out (the session change stops the download): nothing to wait for.
                if (probe() != false) {
                    false
                } else {
                    connectivity.reportFailure()
                    while (probe() == false) delay(SERVER_RETRY_MS)
                    true
                }
            },
            onEnded = platform.downloadBackground::ended,
            onProgressed = { platform.downloadBackground.progressed() },
        )
    }

    /** What the platform asks of the downloads while the app is in the background, or the user in a notification. */
    private val backgroundQueue = object : BackgroundQueue {
        override fun hold(held: Boolean) = downloadManager.hold(held)

        override fun cancel(itemId: String?) {
            scope.launch {
                try {
                    if (itemId == null) downloadManager.cancelAll() else downloadManager.cancel(itemId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    println("Couldn't cancel the download: $e") // its row says so too
                }
            }
        }
    }

    /**
     * The back stack, kept for the life of the process so a re-created window (an Android
     * rotation, a new iOS scene) shows the same screens. Read it only after [start].
     */
    val navigator: Navigator by lazy {
        Navigator(if (sessionRepository.session.value == null) Route.Login else Route.Home)
    }

    /** Work that must finish before the process exits, such as telling the server about a sign-out. */
    private val pendingWork = SupervisorJob(scope.coroutineContext[Job])

    /** For work that must not be cut off at exit (a sign-out, a playback stop report); [finishPendingWork] waits for it. */
    val pendingScope = CoroutineScope(scope.coroutineContext + pendingWork)

    /** What the user chose on the settings screen; a change made right before the app quits is still saved. */
    val settings = SettingsStore(database.keyValueDao(), pendingScope)

    /** Whether the app saves battery now: the user's setting, or the device's own mode where that is followed. */
    val batterySaverActive: StateFlow<Boolean> = combine(
        settings.batterySaverMode.value,
        platform.systemBatterySaver,
        ::isBatterySaverActive,
    ).stateIn(
        scope,
        SharingStarted.Eagerly,
        isBatterySaverActive(settings.batterySaverMode.value.value, platform.systemBatterySaver.value),
    )

    /** Every player's reports, in order, as pending work. */
    val playbackReports = ReportQueue(pendingScope)

    /** What the user's other devices play, and how to go on with it here. */
    val playbackTransfer = PlaybackTransfer(
        sessions = { device -> api.sessions(device) },
        command = { session, command -> api.sendPlaystateCommand(session, command, takenOver = command == "Stop") }, // it stops there because it goes on here
        userId = { sessionRepository.session.value?.userId },
        deviceId = clientInfo.deviceId,
        listen = { onOpen, onSessions -> api.listen(onOpen, first = SESSIONS_START) { message -> sessionsMessage(message)?.let { onSessions(it) } } },
    )

    /** The playback that another device took over from this one, for the user to hear of. */
    val takenOver = TakenOverNotice()

    /** What playback changed, so screens coming back refresh just those items. */
    val watchStateChanges = WatchStateChanges()

    /**
     * Signs out at once and tells the server in the background, after the playback reports made
     * with that session (a player's stop report); see [finishPendingWork].
     */
    fun signOut() {
        val ended = sessionRepository.session.value // the one on screen now, not whatever is current later
        pendingScope.launch {
            sessionRepository.signOut(ended, beforeLogout = { withTimeoutOrNull(timeouts.reportsWaitMs) { playbackReports.flush() } })
        }
    }

    /** Waits up to [timeoutMs] for background work that must not be cut off at exit. */
    suspend fun finishPendingWork(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) { pendingWork.children.toList().forEach { it.join() } }
    }

    fun pendingWorkDone(): Boolean = pendingWork.children.none { it.isActive }

    /** Closes the database, HTTP connections, and platform resources. */
    fun close() {
        platform.close()
        http.close()
        database.close()
    }

    /** Loads the stored session, starts watching the server, and resumes the download queue. */
    suspend fun start() {
        // Listing the device's codecs takes a moment: done now, off the caller's thread, so the first play finds it ready.
        scope.launch(Dispatchers.Default) { runCatching { platform.deviceCapabilities() } } // a failure here is met again, and handled, at the first play
        settings.load()
        sessionRepository.load()
        connectivity.start()
        platform.downloadBackground.attach(backgroundQueue)
        downloadManager.start()
        // It asks the database at every progress: not where nobody looks (desktop).
        if (platform.downloadBackground !== NoDownloadBackground) scope.launch { downloadManager.status.collect(platform.downloadBackground::show) }
        // A new session means a server to check now, not at the next retry.
        val loaded = sessionRepository.session.value
        scope.launch { sessionRepository.session.changesFrom(loaded).collect { connectivity.reportFailure() } }
        scope.launch { sessionRepository.session.collect { if (it == null) takenOver.dismiss() } }
        sidebarLibraries.start(scope)
        val owner = sessionRepository.session.map { s -> s?.let { it.serverId to it.userId } }.stateIn(scope, SharingStarted.Eagerly, null)
        subtitlePrefs.start(scope, owner = owner, connection = connectivity.state)
        // The whole library, saved in the background while the server is reachable, for offline browsing.
        LibrarySync({ libraryRepository.libraries() }, libraryRepository, libraryRepository).start(
            scope,
            owner = owner,
            connection = connectivity.state,
            lastRuns = database.keyValueDao(),
            clock = { Clock.System.now().toEpochMilliseconds() },
            batterySaver = batterySaverActive,
        )
    }

    companion object {
        /**
         * How long to wait for playback reports still on their way. A sign-out waits this long before revoking the
         * session, and Play or a screen shown after the player before reading the position.
         */
        val REPORTS_WAIT_MS = ServerTimeouts().reportsWaitMs

        /** How long the app waits at exit for pending work. */
        val EXIT_WAIT_MS = ServerTimeouts().exitWaitMs

        /** Builds and starts the graph, reporting any failure (including native library errors) instead of throwing. */
        suspend fun startOrFail(
            createPlatform: () -> PlatformServices,
            scope: CoroutineScope,
            start: suspend (AppGraph) -> Unit = { it.start() },
        ): Startup {
            var platform: PlatformServices? = null
            var graph: AppGraph? = null
            return try {
                val created = createPlatform().also { platform = it }
                Startup.Ready(create(created, scope).also { graph = it; start(it) })
            } catch (e: CancellationException) {
                graph?.close()
                throw e
            } catch (e: Throwable) {
                e.printStackTrace()
                // The error screen stays up a while: release the database file and connections now.
                try {
                    graph?.close()
                } catch (_: Throwable) {
                }
                val folder = try {
                    platform?.dirs?.root?.toString()
                } catch (_: Throwable) {
                    null
                }
                Startup.Failed(folder, e.message ?: e.toString())
            }
        }

        @OptIn(ExperimentalUuidApi::class)
        suspend fun create(
            platform: PlatformServices,
            scope: CoroutineScope,
            http: HttpClient = createHttpClient(platform.httpEngine),
            timeouts: ServerTimeouts = ServerTimeouts(),
        ): AppGraph {
            var database: AppDatabase? = null
            try {
                val db = platform.databaseBuilder()
                    .setDriver(BundledSQLiteDriver())
                    .setQueryCoroutineContext(Dispatchers.IO)
                    .build()
                    .also { database = it }
                // Room opens the file lazily: a corrupt or locked database fails here.
                val keyValues = db.keyValueDao()
                val deviceId = keyValues.get(DEVICE_ID_KEY)
                    ?: Uuid.random().toString().also { keyValues.put(KeyValueEntity(DEVICE_ID_KEY, it)) }
                val clientInfo = ClientInfo(deviceName = platform.deviceName, deviceId = deviceId)
                return AppGraph(platform, scope, db, clientInfo, http, timeouts)
            } catch (e: Throwable) {
                http.close()
                try {
                    database?.close()
                } catch (_: Throwable) {
                }
                throw e
            }
        }

        private const val DEVICE_ID_KEY = "device_id"

        /** How often the download queue checks whether an unreachable server is back, like Connectivity. */
        private const val SERVER_RETRY_MS = 30_000L
    }
}
