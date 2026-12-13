package dev.jellyfinrust.client.download

import dev.jellyfinrust.client.api.ClientInfo
import dev.jellyfinrust.client.api.Credentials
import dev.jellyfinrust.client.api.Fields
import dev.jellyfinrust.client.api.JellyfinApi
import dev.jellyfinrust.client.api.createHttpClient
import dev.jellyfinrust.client.api.platformEngine
import dev.jellyfinrust.client.data.Session
import dev.jellyfinrust.client.data.db.DownloadState
import dev.jellyfinrust.client.storage.AppDirs
import dev.jellyfinrust.client.storage.Owner
import dev.jellyfinrust.client.storage.freeBytes
import dev.jellyfinrust.client.testing.inMemoryDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Downloads Test Show and Test Movie from a real server, only with -Pjfr.liveServer=<url>. The data
 * folder is left in the temp directory (printed) for inspection with `ls -la`.
 */
class DownloadLiveTest {
    private val base: String? = System.getProperty("jfr.liveServer")

    @Test
    fun downloadsTestShowAndTestMovie() = runBlocking {
        assumeTrue("set -Pjfr.liveServer to run", base != null)
        val root = Path(SystemTemporaryDirectory, "jfr-live-downloads")
        deleteTree(root)
        val dirs = AppDirs(root)
        val http = createHttpClient(platformEngine)
        val clientInfo = ClientInfo("live-test", "live-test-downloads")
        val session = MutableStateFlow<Session?>(null)
        val api = JellyfinApi(http, clientInfo) { session.value?.let { Credentials(it.serverUrl, it.userId, it.token) } }
        val auth = api.authenticate(base!!, "admin", "admin").result
        session.value = Session(base, auth.serverId, auth.user.id, auth.user.name, auth.accessToken)
        val owner = Owner(auth.serverId, auth.user.id)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val db = inMemoryDb()
        val manager = DownloadManager(
            scope, db.downloadDao(), db.offlineContainerDao(), api, DownloadTransfer(http), DownloadAssets(http, dirs, clientInfo),
            dirs, SystemFileSystem, ::freeBytes, session, clientInfo, { System.currentTimeMillis() },
        )
        manager.start()
        try {
            val views = api.userViews()
            val shows = views.first { it.name == "Shows" }
            val movies = views.first { it.name == "Movies" }
            val show = api.items(shows.id, listOf("Series"), 0, 50, Fields.GRID).items.first { it.name == "Test Show" }
            val movie = api.items(movies.id, listOf("Movie"), 0, 50, Fields.GRID).items.first { it.name == "Test Movie" }

            assertEquals(3, api.downloadableEpisodeIds(show.id).size)
            val season1 = api.seasons(show.id).first { it.indexNumber == 1 }
            assertEquals(2, api.downloadableEpisodeIds(show.id, season1.id).size)
            manager.requestSeries(show.id)
            manager.requestItem(movie.id)
            withTimeout(120_000) {
                manager.downloads().first { rows -> rows.size == 4 && rows.all { it.state == DownloadState.Done || it.state == DownloadState.Failed } }
            }

            val rows = manager.downloads().first()
            println("LIVE downloads in $root:")
            for (row in rows) {
                println("  ${row.kind} ${row.title} ${row.state} ${row.error ?: ""} ${row.downloadedBytes}/${row.expectedBytes} ${row.container}")
                assertEquals(DownloadState.Done, row.state, row.error)
                val source = api.item(row.itemId).mediaSources!!.first()
                val file = dirs.mediaFile(owner, row.itemId, row.container)
                assertEquals(source.size, SystemFileSystem.metadataOrNull(file)?.size, "size of $file")
                assertTrue(SystemFileSystem.exists(dirs.imageFile(owner, row.itemId)), "poster of ${row.title}")
            }
            assertEquals(listOf(10_001L, 10_002L, 20_001L), rows.filter { it.kind == "Episode" }.map { it.sortKey })
            assertTrue(SystemFileSystem.exists(dirs.imageFile(owner, show.id)), "series poster")
            val local = assertNotNull(manager.localMedia(movie.id))
            println("LIVE movie: ${local.path} subtitles=${local.subtitles}")
            assertTrue(local.subtitles.isNotEmpty(), "external subtitle saved")
        } finally {
            scope.cancel()
            api.logout()
        }
    }

    private fun deleteTree(path: Path) {
        val meta = SystemFileSystem.metadataOrNull(path) ?: return
        if (meta.isDirectory) SystemFileSystem.list(path).forEach(::deleteTree)
        SystemFileSystem.delete(path)
    }
}
