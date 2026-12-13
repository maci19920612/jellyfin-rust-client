# Desktop Client with Offline Playback Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A bundled Compose Multiplatform desktop client for the Jellyfin-compatible server in
`../rust-impl`: sign in, browse movies and series, stream through libmpv, download movies, episodes,
seasons and series into private storage, and play them offline.

**Architecture:** One KMP library module `shared` holds the API client, Room database, download
manager, playback logic and all Compose screens (`commonMain`), plus the libmpv player (`jvmMain`).
Thin entry-point modules: `desktopApp` (JVM, packaging, libmpv staging), `androidApp`, `iosApp`. Screens
are stateless `…Content(state, callbacks)` composables driven by per-route `ScreenModel`s kept by a
small custom `Navigator`.

**Tech Stack:** Kotlin 2.5.0, Compose Multiplatform 1.13.0 (material3 1.13.0, material-icons-core 1.7.3),
AGP 9.5.3 (`com.android.kotlin.multiplatform.library`), Gradle 9.9.4, Ktor 3.6.2 (OkHttp on JVM/Android,
Darwin on iOS), kotlinx.serialization 1.13.0, kotlinx.coroutines 1.11.0, kotlinx-io 0.9.3, Room 2.8.5 +
KSP 2.3.15 + sqlite-bundled 2.7.1, Coil 3.7.0 (coil-network-ktor3), JNA 5.19.1, foojay resolver 1.0.0.

**Spec:** `docs/superpowers/specs/2026-12-13-desktop-client-design.md`

## Global Constraints

- Package and bundle id `dev.jellyfinrust.client`; display name `Jellyfin Rust`; client name in the auth header `Jellyfin Rust`.
- The KMP JVM target is `jvm()` (source sets `jvmMain`, `jvmTest`); the spec's "desktopMain" means `jvmMain`.
- JDK toolchain 21 (provisioned by foojay, vendor Adoptium) for compiling and packaging; Android bytecode target 17. Android compileSdk 36, minSdk 26, targetSdk 36.
- iOS targets: `iosArm64`, `iosSimulatorArm64`; static framework `Shared`.
- Private data root: macOS `~/Library/Application Support/JellyfinRust`, Windows `%LOCALAPPDATA%\JellyfinRust`, Linux `$XDG_DATA_HOME/jellyfin-rust` (default `~/.local/share/jellyfin-rust`), Android `Context.filesDir`, iOS Application Support.
- Files under the root: `db/app.db`, `downloads/<itemId>/media.<container>` (`.part` while downloading), `downloads/<itemId>/subs/<index>.<ext>`, `images/<itemId>/primary.jpg`, `cache/images/`.
- Nothing is ever written outside the private data root.
- Images are always requested with `fillWidth`/`fillHeight` at display size and `quality=80`. Coil memory cache 64 MB, disk cache 200 MB.
- Lists page 50 items at a time.
- Downloads: one at a time, 64 KB buffer, progress written at most every 500 ms, free-space margin 500 MB, three retries with backoff 2 s, 10 s, 30 s, 404 fails immediately.
- Playback: progress reported every 10 s; UI position updates at most 4 per second; controls hide after 3 s without mouse movement; seek step 10 s; volume step 5.
- mpv options: `vo=libmpv`, `hwdec=auto-copy-safe`, `config=no`, `osc=no`, `input-default-bindings=no`, `input-vo-keyboard=no`, `terminal=no`, `keep-open=yes`, `idle=yes`, `demuxer-max-bytes=64MiB`, `demuxer-max-back-bytes=16MiB`.
- Connectivity probe: `GET /System/Info/Public`, 5 s timeout, every 30 s while offline.
- Desktop JVM flags: `-XX:+UseSerialGC -Xmx512m`.
- libmpv sources (pinned, SHA-256 checked): macOS media-kit `libmpv-darwin-build` v0.7.3 `video-default` (mpv 0.36.0; arm64 SHA-256 `9137a736c97dd8429a51b2dbbf061b69e879b0b69dc88b9d3a200d2354166af5`); Windows official mpv v0.42.0 `libmpv-v0.42.0-<arch>-w64-mingw32-lgpl.zip`; Linux built in a pinned `debian:trixie` container.
- Every task: unit tests and Compose UI tests for what it adds, a manual check in the running desktop app (or the stated manual check where no UI exists yet), and one commit per coherent change. No `Co-Authored-By` trailer.
- Work happens on one branch per feature (`feat/<name>`). A feature ends with the review loop: review the branch diff against `main`, fix every finding (one commit each), review again until clean, then `git merge --ff-only` into `main`.

## Review Focus

1. **Server URL as typed** (`192.168.1.5:8096`, trailing `/`, `/web` suffix, `https://`, spaces) must normalise to a working base URL. Pinned by `normalizeServerUrl` tests in Task 4.
2. **Server-supplied strings used in file paths** (item id with `/` or `..`, container `mov,mp4,m4a`, empty container) must never escape the downloads folder or produce a broken file name. Pinned by `AppDirs` tests in Task 4.
3. **Interrupted or misbehaving transfers** (server answers `200` to a `Range` request, the connection drops mid-body, the app quits mid-download, the disk fills up) must resume or restart cleanly, and a partial file must never be playable. Pinned by `DownloadTransfer` and `DownloadManager` tests in Task 12.
4. **A revoked or expired token** (`401` on any call while online) must send the user to sign-in without deleting downloads. Pinned by `SessionRepository` and `App` tests in Tasks 4 and 5.
5. **Sign-out while a download runs** must stop the transfer (the row goes back to `Queued`), and another user signing in must not see or play the first user's downloads. Pinned by `DownloadManager` tests in Task 12 and the offline tests in Task 14.

---

## Feature 1: Bootstrap (branch `feat/bootstrap`)

### Task 1: Gradle project with desktop, Android and iOS apps

**Files:**
- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `gradle/wrapper/*`, `gradlew`, `gradlew.bat`
- Create: `shared/build.gradle.kts`, `shared/src/commonMain/kotlin/dev/jellyfinrust/client/ui/App.kt`
- Create: `desktopApp/build.gradle.kts`, `desktopApp/src/main/kotlin/dev/jellyfinrust/client/desktop/Main.kt`
- Create: `androidApp/build.gradle.kts`, `androidApp/src/main/AndroidManifest.xml`, `androidApp/src/main/kotlin/dev/jellyfinrust/client/android/MainActivity.kt`, `androidApp/src/main/res/xml/network_security_config.xml`
- Create: `shared/src/iosMain/kotlin/dev/jellyfinrust/client/MainViewController.kt`, `iosApp/` (from Kotlin/KMP-App-Template's `iosApp`, renamed: `APP_NAME=Jellyfin Rust`, `BUNDLE_ID=dev.jellyfinrust.client`)
- Test: `shared/src/commonTest/kotlin/dev/jellyfinrust/client/SmokeTest.kt`, `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/ui/AppUiTest.kt`
- Modify: `CLAUDE.md` (add a Commands section)

**Interfaces:**
- Produces: `@Composable fun App()` in `ui/App.kt` (later tasks change its signature to `App(graph: AppGraph)`); `fun MainViewController(): UIViewController` for iOS; desktop `main()` opening a window titled `Jellyfin Rust`, 1280×800.

- [ ] **Step 1:** Generate the wrapper with `gradle wrapper --gradle-version 9.9.4` and write the build files from the Kotlin/KMP-App-Template layout (no web targets, no Koin, no navigation library), with the versions from Tech Stack. `shared` applies `kotlinMultiplatform`, `androidMultiplatformLibrary`, `composeMultiplatform`, `composeCompiler`, `kotlinxSerialization`, `ksp`, `androidx.room`. Root applies the foojay convention plugin; every module uses `jvmToolchain(21)`.
- [ ] **Step 2:** Write `SmokeTest` (`assertEquals("Jellyfin Rust", AppInfo.NAME)`) and `AppUiTest.showsAppName` (`runComposeUiTest { setContent { App() }; onNodeWithText("Jellyfin Rust").assertExists() }`), with `AppInfo` in `commonMain` holding `NAME` and `VERSION = "1.0.0"`.
- [ ] **Step 3:** Run `./gradlew :shared:jvmTest`. Expected: BUILD SUCCESSFUL, 2 tests passed.
- [ ] **Step 4:** Run `./gradlew :androidApp:assembleDebug` and `xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -sdk iphonesimulator -destination 'generic/platform=iOS Simulator' build CODE_SIGNING_ALLOWED=NO`. Expected: both succeed.
- [ ] **Step 5 (manual):** Run `./gradlew :desktopApp:run`, take a screenshot, and confirm a 1280×800 window titled "Jellyfin Rust" shows the app name.
- [ ] **Step 6:** Add to `CLAUDE.md` a Commands section listing the commands from Steps 3–5, and the iOS and Android commands marked "compile only".
- [ ] **Step 7:** Commit: `Bootstrap the KMP project with desktop, Android and iOS apps`.

### Task 2: Repeatable test server and media

**Files:**
- Create: `scripts/make-test-media.sh`, `scripts/dev-server.sh`, `scripts/seed-server.sh`, `scripts/README.md`

**Interfaces:**
- Produces:
  - `scripts/dev-server.sh [scratch-dir]` (default scratch `$TMPDIR/jfr-dev`) starts `../rust-impl/start.sh --host 127.0.0.1 --port 8150 --data-dir <scratch>/data --media <scratch>/media` in the background, waits until `/System/Info/Public` answers, and prints the PID.
  - `scripts/seed-server.sh` completes the startup wizard with user `admin`, password `admin`, then creates the libraries `Movies` (movies, `<media>/Movies`) and `Shows` (tvshows, `<media>/Shows`) and waits for the scan to finish.
  - The test media:
    - `Movies/Test Movie (2020)/Test Movie (2020).mkv`: 60 s, 1280×720 H.264 + AAC, an embedded English SRT track, and a sidecar `Test Movie (2020).en.srt`.
    - `Movies/Perf Clip (2021)/Perf Clip (2021).mp4`: 60 s, 1920×1080, 30 fps, H.264.
    - `Shows/Test Show/Season 01/Test Show S01E01.mp4` and `S01E02.mp4`, and `Season 02/Test Show S02E01.mp4`, 20 s each, 640×360.

- [ ] **Step 1:** Write `make-test-media.sh <media-dir>` using `ffmpeg -f lavfi` (`testsrc2`, `sine`). Use the startup and library routes in `../rust-impl/crates/jf-api/src/routes/startup.rs` and `library.rs` for `seed-server.sh`.
- [ ] **Step 2 (manual):** Run `scripts/dev-server.sh && scripts/seed-server.sh`, then `curl` `/Users/AuthenticateByName` and `/Users/{id}/Items?Recursive=true&IncludeItemTypes=Movie,Series`. Expected: 2 movies and 1 series. Stop the server by its PID.
- [ ] **Step 3:** Commit: `Add scripts for a repeatable test server and media`.
- [ ] **Step 4:** Review loop for Feature 1, then merge into `main`.

## Feature 2: Sign-in (branch `feat/sign-in`)

### Task 3: API client

**Files:**
- Create in `shared/src/commonMain/kotlin/dev/jellyfinrust/client/api/`: `ClientInfo.kt`, `ApiModels.kt`, `ApiUrls.kt`, `JellyfinApi.kt`, `ApiErrors.kt`, `HttpClients.kt`
- Create: `shared/src/{jvmMain,androidMain,iosMain}/kotlin/dev/jellyfinrust/client/api/PlatformEngine.<target>.kt`
- Test: `shared/src/commonTest/kotlin/dev/jellyfinrust/client/api/{ClientInfoTest,ApiUrlsTest,JellyfinApiTest}.kt`

**Interfaces:**
- Produces:
  - `data class ClientInfo(val deviceName: String, val deviceId: String, val clientName: String = AppInfo.NAME, val version: String = AppInfo.VERSION)`
  - `fun authorizationHeader(info: ClientInfo, token: String?): String`. Format: `MediaBrowser Client="…", Device="…", DeviceId="…", Version="…"` plus `, Token="…"` when the token is non-null. Each value is percent-encoded (UTF-8, `encodeURLParameter`).
  - `data class Credentials(val baseUrl: String, val userId: String, val token: String)`
  - DTOs, `@Serializable`, `@SerialName` in PascalCase:
    - `BaseItemDto(Id, Name, Type, ServerId?, SeriesId?, SeriesName?, SeasonId?, SeasonName?, IndexNumber?, ParentIndexNumber?, ProductionYear?, Overview?, RunTimeTicks?, OfficialRating?, CommunityRating?, CollectionType?, ChildCount?, ImageTags: Map<String,String> = emptyMap(), BackdropImageTags: List<String> = emptyList(), SeriesPrimaryImageTag?, UserData: UserItemDataDto?, MediaSources: List<MediaSourceInfo>?)`
    - `UserItemDataDto(PlaybackPositionTicks = 0, Played = false, LastPlayedDate?)`
    - `MediaSourceInfo(Id, Container?, Size?, RunTimeTicks?, MediaStreams = emptyList())`
    - `MediaStream(Index, Type, Codec?, Language?, Title?, DisplayTitle?, IsExternal = false, IsDefault = false)`
    - `ItemsResult(Items, TotalRecordCount, StartIndex = 0)`, `AuthenticationResult(User: UserDto, AccessToken, ServerId)`, `UserDto(Id, Name)`, `PublicSystemInfo(Id, ServerName?, Version?)`
    - `PlaybackReport(ItemId, MediaSourceId?, PositionTicks = 0, IsPaused = false, PlaySessionId?, PlayMethod = "DirectPlay")`
  - `val ApiJson: Json` with `ignoreUnknownKeys`, `explicitNulls = false`, `coerceInputValues`.
  - `fun createHttpClient(engine: HttpClientEngineFactory<*>): HttpClient`: ContentNegotiation with `ApiJson`, `HttpTimeout` (connect 10 s, socket 30 s), `expectSuccess = false`. `expect val platformEngine: HttpClientEngineFactory<*>`.
  - `object ApiUrls`:
    - `image(base, itemId, type = "Primary", tag: String?, fillWidth: Int, fillHeight: Int? = null, quality = 80)` gives `{base}/Items/{id}/Images/{type}?fillWidth=…[&fillHeight=…]&quality=80[&tag=…]`.
    - `stream(base, itemId, mediaSourceId: String?)` gives `{base}/Videos/{id}/stream?static=true[&mediaSourceId=…]`.
    - `subtitle(base, itemId, mediaSourceId, index, format)` gives `{base}/Videos/{id}/{msid}/Subtitles/{index}/Stream.{format}`.
    - `subtitleFormat(codec: String?): String` maps `subrip`/`srt`/null→`srt`, `ass`→`ass`, `ssa`→`ssa`, `webvtt`/`vtt`→`vtt`, anything else→`srt`.
  - Errors: `sealed class ApiException : Exception` with `Unauthorized`, `NotFound`, `Http(val status: Int)`, `Network(cause)` (any `IOException`/timeout), `InvalidResponse(cause)`.
  - `class JellyfinApi(http: HttpClient, clientInfo: ClientInfo, credentials: () -> Credentials?)`. Every call throws `ApiException`:
    - `suspend fun publicInfo(baseUrl: String): PublicSystemInfo`: `GET /System/Info/Public`, 5 s request timeout.
    - `suspend fun authenticate(baseUrl, username, password): AuthenticationResult`: `POST /Users/AuthenticateByName` with `{"Username","Pw"}`.
    - `suspend fun userViews(): List<BaseItemDto>`: `GET /UserViews?userId=`.
    - `suspend fun items(parentId: String, includeItemTypes: List<String>, startIndex: Int, limit: Int, fields: List<String>): ItemsResult`: `GET /Users/{userId}/Items` with `Recursive=true`, `SortBy=SortName`, `SortOrder=Ascending`, `ImageTypeLimit=1`, `EnableImageTypes=Primary,Backdrop`.
    - `suspend fun item(itemId: String): BaseItemDto`: `GET /Users/{userId}/Items/{itemId}`.
    - `suspend fun seasons(seriesId: String): List<BaseItemDto>` and `suspend fun episodes(seriesId: String, seasonId: String? = null, fields: List<String> = listOf("Overview","MediaSources")): List<BaseItemDto>`.
    - `suspend fun resume(limit: Int = 12): List<BaseItemDto>` (`MediaTypes=Video`), `suspend fun latest(parentId: String, limit: Int = 16): List<BaseItemDto>`.
    - `suspend fun reportStart(r: PlaybackReport)`, `reportProgress(r)`, `reportStopped(r)`: the three `/Sessions/Playing*` routes.
    - `suspend fun logout()`: `POST /Sessions/Logout`, best effort.
  - Field-list constants in `object Fields`: `GRID = listOf("ProductionYear")`, `DETAILS = listOf("Overview","MediaSources","Genres","OfficialRating","CommunityRating","ProductionYear")`.

- [ ] **Step 1:** Write `ClientInfoTest`:
  - `headerWithoutToken`: exact string for `ClientInfo("Mac", "abc")`.
  - `headerWithToken`: ends with `, Token="t1"`.
  - `headerEncodesQuotesAndNonAscii`: device `Dávid "M"` appears as `D%C3%A1vid%20%22M%22`.
- [ ] **Step 2:** Write `ApiUrlsTest`: one exact URL per builder, and every `subtitleFormat` mapping.
- [ ] **Step 3:** Write `JellyfinApiTest` against Ktor `MockEngine`:
  - `authenticateSendsCredentialsAndHeader`: method, path, JSON body and `Authorization` header without a token.
  - `itemsSendsPagingAndFields`: `StartIndex=50&Limit=50`, `Fields=ProductionYear`, path contains the user id.
  - `parsesItemWithUnknownFields`: rust-impl-shaped JSON with extra keys gives the DTO.
  - `mapsStatusCodes`: 401→`Unauthorized`, 404→`NotFound`, 500→`Http(500)`.
  - `mapsNetworkFailure`: the engine throws `IOException`, the call throws `Network`.
  - `callWithoutCredentialsFails`: throws `Unauthorized`.
- [ ] **Step 4:** Run `./gradlew :shared:jvmTest`. Expected: the new tests fail (unresolved references).
- [ ] **Step 5:** Implement the files above.
- [ ] **Step 6:** Run `./gradlew :shared:jvmTest`. Expected: all pass.
- [ ] **Step 7 (manual):** Add `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/api/LiveServerTest.kt`. It runs only when `-Pjfr.liveServer=http://127.0.0.1:8150` is passed (Gradle forwards it as a system property; otherwise `assumeTrue` skips it), signs in as admin/admin, and lists views and items. Run it against `scripts/dev-server.sh`. Expected: it passes and shows the 2 views.
- [ ] **Step 8:** Commit: `Add the Jellyfin API client`.

### Task 4: Storage, database, session and connectivity

**Files:**
- Create in `shared/src/commonMain/kotlin/dev/jellyfinrust/client/`:
  - `storage/AppDirs.kt`, `storage/FreeSpace.kt` (expect)
  - `data/db/Entities.kt`, `data/db/Daos.kt`, `data/db/AppDatabase.kt`
  - `data/SessionRepository.kt`, `data/Connectivity.kt`, `data/ServerUrl.kt`
  - `platform/PlatformServices.kt`, `AppGraph.kt`
- Create in `shared/src/jvmMain/kotlin/dev/jellyfinrust/client/`: `storage/DesktopAppDirs.kt`, `storage/FreeSpace.jvm.kt`, `platform/DesktopPlatformServices.kt`
- Create the Android and iOS actuals: `storage/FreeSpace.*.kt` and `platform/*PlatformServices.kt`
- Test in `shared/src/commonTest/kotlin/dev/jellyfinrust/client/`: `storage/AppDirsTest.kt`, `data/ServerUrlTest.kt`, `data/ConnectivityTest.kt`
- Test in `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/`: `storage/DesktopAppDirsTest.kt`, `data/SessionRepositoryTest.kt`, `testing/TestDb.kt` (an in-memory Room builder)

**Interfaces:**
- Consumes: `JellyfinApi`, `Credentials`, `ClientInfo`, `ApiException` (Task 3).
- Produces:
  - `class AppDirs(val root: Path)` (kotlinx-io `Path`):
    - `database`, `downloadsRoot`, `imageCache`
    - `downloadDir(itemId)`, `mediaFile(itemId, container)`, `partFile(itemId, container)`, `subtitleFile(itemId, index, ext)`, `imageFile(itemId)`
    - `fun safeId(id: String): String` keeps only `[A-Za-z0-9-]` and throws `IllegalArgumentException` if the result is empty or differs from the input.
    - `fun safeContainer(container: String?): String` takes the first comma-separated token, lowercases it, keeps only `[a-z0-9]`, and falls back to `bin`.
  - `expect fun freeBytes(path: Path): Long`.
  - `fun desktopDataRoot(osName: String, env: Map<String, String>, userHome: String): String`, following the Global Constraints paths.
  - `fun normalizeServerUrl(input: String): String`: trims; adds `http://` when there is no scheme; removes trailing `/` and a trailing `/web`; throws `IllegalArgumentException("Enter a server address")` on blank input.
  - Room entities:
    - `SessionEntity(id = 0, serverUrl, serverId, userId, userName, token)`
    - `KeyValueEntity(key, value)`
    - `DownloadEntity(itemId, serverId, userId, kind, seriesId?, seasonId?, title, sortKey: Long, metadataJson, mediaSourceId?, container, expectedBytes, downloadedBytes, state, error?, createdAt)`
    - `OfflineContainerEntity(itemId, serverId, userId, kind, seriesId?, title, sortKey, metadataJson, createdAt)`
    - `PlaybackPositionEntity(itemId, positionTicks, played, updatedAt, synced)`
    - `enum class DownloadState { Queued, Downloading, Paused, Done, Failed }`, stored by name.
  - DAOs:
    - `SessionDao`: `observe(): Flow<SessionEntity?>`, `get()`, `upsert`, `clear`.
    - `KeyValueDao`: `get(key)`, `put`.
    - `DownloadDao`: `observeForUser(serverId, userId): Flow<List<DownloadEntity>>`, `observe(itemId): Flow<DownloadEntity?>`, `get(itemId)`, `nextQueued(serverId, userId)` (oldest `createdAt`), `upsert`, `updateProgress(itemId, bytes)`, `updateState(itemId, state, error)`, `delete(itemId)`, `resetDownloading()` (Downloading→Queued), `forSeries(seriesId)`, `forSeason(seasonId)`.
    - `OfflineContainerDao`: `observeForUser`, `upsert`, `delete`, `get`.
    - `PlaybackPositionDao`: `get`, `upsert`, `unsynced()`, `markSynced(itemId, updatedAt)` (only if `updatedAt` is unchanged).
    - `AppDatabase` (version 1, `exportSchema` to `shared/schemas`) with an `expect object AppDatabaseConstructor`.
  - `data class Session(val serverUrl: String, val serverId: String, val userId: String, val userName: String, val token: String)`, with `fun Session.credentials(): Credentials`.
  - `sealed class SignInError : Exception` with `InvalidCredentials`, `ServerUnreachable`, `NotAServer`, `Other(message)`.
  - `class SessionRepository(dao: SessionDao, api: JellyfinApi)`:
    - `val session: StateFlow<Session?>`, `suspend fun load()`
    - `suspend fun signIn(serverInput: String, username: String, password: String): Session` (throws `SignInError`): normalise, `publicInfo` (failure→`ServerUnreachable`, bad JSON→`NotAServer`), `authenticate` (401→`InvalidCredentials`), persist.
    - `suspend fun signOut()`: best-effort logout, then clear. Downloads are untouched.
    - `suspend fun onUnauthorized()`: clear without calling the server.
  - `enum class ConnectionState { Unknown, Online, Offline }`.
  - `class Connectivity(scope: CoroutineScope, probe: suspend () -> Boolean, retryIntervalMs: Long = 30_000)`:
    - `val state: StateFlow<ConnectionState>`
    - `fun start()`: probes now; while Offline, probes every interval.
    - `fun reportFailure()`: re-probe now.
    - `fun reportSuccess()`: set Online.
    - `suspend fun <T> guard(block: suspend () -> T): T` reports `ApiException.Network` as a failure and rethrows.
  - `interface PlatformServices`:
    - `val dirs: AppDirs`, `val deviceName: String`, `val httpEngine: HttpClientEngineFactory<*>`
    - `fun databaseBuilder(): RoomDatabase.Builder<AppDatabase>`
    - `fun createVideoPlayer(): VideoPlayer?` (returns `null` until Task 10 adds `VideoPlayer`; declare that interface here as an empty placeholder in `playback/VideoPlayer.kt`)
    - `@Composable fun VideoSurface(player: VideoPlayer, modifier: Modifier)`
  - `class AppGraph(platform: PlatformServices, scope: CoroutineScope)` builds the database (bundled driver, `Dispatchers.IO` query context), the `deviceId` (a UUID created once and stored in `KeyValueDao` under `device_id`), `ClientInfo`, `HttpClient`, `JellyfinApi` (credentials from `sessionRepository.session.value`), `SessionRepository` and `Connectivity` (probe = `publicInfo` of the session's server, `false` when there is no session).

- [ ] **Step 1:** Write the tests:
  - `AppDirsTest`: `safeIdAcceptsGuid`, `safeIdRejectsTraversal` (`../x`, `a/b`, empty all throw), `safeContainerTakesFirstToken` (`mov,mp4,m4a`→`mov`), `safeContainerFallsBack` (null, empty, `"../"` all give `bin`), `paths` (exact relative layout under the root).
  - `ServerUrlTest`: each Review Focus 1 input gives its expected base URL; blank input throws.
  - `DesktopAppDirsTest`: one case per OS and the XDG fallback.
  - `ConnectivityTest` (virtual time):
    - `startsUnknownThenOnline`
    - `offlineProbesEvery30s`: the probe call count after 65 s is 3.
    - `failureTriggersProbe`
    - `guardReportsNetworkErrors`
  - `SessionRepositoryTest` (MockEngine, in-memory DB):
    - `signInPersistsSession`
    - `wrongPasswordIsInvalidCredentials`
    - `unreachableServer`
    - `notAServer` (HTML body)
    - `signOutClearsSessionKeepsDownloads` (insert a `DownloadEntity` first; it is still present)
    - `onUnauthorizedClears`
    - `loadRestoresSession`
- [ ] **Step 2:** Run `./gradlew :shared:jvmTest`. Expected: the new tests fail to compile.
- [ ] **Step 3:** Implement the files above, including the Android and iOS actuals (`StatFs`; `NSFileManager.attributesOfFileSystemForPath` → `NSFileSystemFreeSize`).
- [ ] **Step 4:** Run `./gradlew :shared:jvmTest :androidApp:assembleDebug :shared:compileKotlinIosSimulatorArm64`. Expected: all pass and compile.
- [ ] **Step 5:** Commit: `Add storage paths, the database, sessions and connectivity`.

### Task 5: App shell, navigation and sign-in screen

**Files:**
- Create in `shared/src/commonMain/kotlin/dev/jellyfinrust/client/ui/`:
  - `navigation/Navigator.kt`, `navigation/ScreenModel.kt`
  - `theme/Theme.kt`, `theme/AppIcons.kt`
  - `components/Sidebar.kt`, `components/StatusViews.kt`
  - `login/LoginModel.kt`, `login/LoginScreen.kt`
- Modify: `ui/App.kt`, `desktopApp/.../Main.kt`, `androidApp/.../MainActivity.kt`, `iosMain/.../MainViewController.kt`
- Test in `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/ui/`: `navigation/NavigatorTest.kt`, `login/LoginModelTest.kt`, `login/LoginScreenUiTest.kt`, `AppUiTest.kt`

**Interfaces:**
- Consumes: `AppGraph`, `SessionRepository`, `SignInError`, `Connectivity` (Task 4).
- Produces:
  - `sealed interface Route` with `Login`, `Home`, `Library(id, name, collectionType)`, `Movie(itemId)`, `Series(itemId)`, `Downloads`, `Player(itemId)`.
  - `class Navigator(start: Route)`:
    - `val entries: List<Entry>` (snapshot state), where `Entry(val route: Route, val key: Long)`
    - `val current: Entry`
    - `fun push(route)`, `fun pop(): Boolean`, `fun resetTo(route)`
    - `fun <T : ScreenModel> model(entry: Entry, create: () -> T): T`, kept per entry
    - Models of removed entries are disposed.
  - `abstract class ScreenModel(context: CoroutineContext = Dispatchers.Main)` with `val scope` and `open fun dispose()`.
  - `@Composable fun JellyfinTheme(content)`: dark Material3 scheme, background `#101010`, primary `#00A4DC`.
  - `object AppIcons`: `ImageVector`s copied from Material Symbols paths (Apache-2.0) for `Pause`, `Download`, `DownloadDone`, `Fullscreen`, `FullscreenExit`, `VolumeUp`, `VolumeOff`, `Subtitles`, `Audiotrack`, `Movie`, `Tv`, `CloudOff`.
  - `data class LoginState(val server: String = "", val username: String = "", val password: String = "", val busy: Boolean = false, val error: String? = null)`.
  - `class LoginModel(sessions: SessionRepository, context)`:
    - `val state: StateFlow<LoginState>`, `onServer/onUsername/onPassword(String)`, `fun submit()`
    - Error copy:
      - `InvalidCredentials` → "Wrong username or password."
      - `ServerUnreachable` → "Can't reach the server. Check the address."
      - `NotAServer` → "That address isn't a Jellyfin server."
      - `Other` → its message.
      - A blank username → "Enter your username."
  - `@Composable fun LoginContent(state, onServer, onUsername, onPassword, onSubmit)`, with test tags `login.server`, `login.username`, `login.password`, `login.submit`, `login.error`. Enter in the password field submits.
  - `@Composable fun App(graph: AppGraph)`:
    - No session → `Login`. A session → `Home` (a placeholder text "Home" until Task 6).
    - When the session becomes `null` (sign-out or 401), `resetTo(Login)`.
    - Layout: `Sidebar` (app name, Home, the libraries slot filled in Task 6, Downloads, Sign out) plus content. The sidebar is hidden on `Login` and `Player`.
  - A 401 from any repository call goes through `SessionRepository.onUnauthorized()`. Repositories wrap calls in `Connectivity.guard` and catch `ApiException.Unauthorized`.

- [ ] **Step 1:** Write the tests:
  - `NavigatorTest`: `pushPop`, `popOnRootReturnsFalse`, `resetToDisposesModels`, `modelIsReusedForSameEntry`.
  - `LoginModelTest` (fake `SessionRepository` via an interface `SignIn` with `suspend fun signIn(server, user, pass): Session`): `blankUsernameShowsError`, `successClearsBusy`, one test per error mapping, `busyWhileSigningIn`.
  - `LoginScreenUiTest`: `showsError`, `submitDisabledWhileBusy`, `enterInPasswordSubmits`.
  - `AppUiTest`: `noSessionShowsLogin`, `sessionShowsHome`, `sessionClearedReturnsToLogin`. Use a `FakePlatformServices` in `jvmTest/testing/` with an in-memory DB and a MockEngine.
- [ ] **Step 2:** Run them. Expected: fail to compile.
- [ ] **Step 3:** Implement. `desktopApp` `main()` builds `DesktopPlatformServices`, an `AppGraph` on an application scope, calls `sessionRepository.load()` and `connectivity.start()`, then shows `App(graph)` in the window.
- [ ] **Step 4:** Run `./gradlew :shared:jvmTest`. Expected: pass.
- [ ] **Step 5 (manual):** Start the dev server and `./gradlew :desktopApp:run`.
  - A wrong password shows "Wrong username or password.", and `127.0.0.1:9` shows "Can't reach the server…".
  - `127.0.0.1:8150` with admin/admin shows Home.
  - After restarting the app it opens on Home; Sign out returns to Login.
- [ ] **Step 6:** Commit: `Add the app shell, navigation and the sign-in screen`.
- [ ] **Step 7:** Review loop for Feature 2, then merge into `main`.

## Feature 3: Browse (branch `feat/browse`)

### Task 6: Home screen, images and sidebar libraries

**Files:**
- Create: `shared/src/commonMain/kotlin/dev/jellyfinrust/client/data/LibraryRepository.kt`
- Create in `shared/src/commonMain/kotlin/dev/jellyfinrust/client/ui/`: `images/ImageLoading.kt`, `components/PosterCard.kt`, `home/HomeModel.kt`, `home/HomeScreen.kt`
- Modify: `ui/App.kt`, `ui/components/Sidebar.kt`
- Test: `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/data/LibraryRepositoryTest.kt`
- Test in `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/ui/`: `home/HomeModelTest.kt`, `home/HomeScreenUiTest.kt`, `components/PosterCardUiTest.kt`

**Interfaces:**
- Consumes: `JellyfinApi`, `Connectivity`, `SessionRepository`, `Navigator` (Tasks 3–5).
- Produces:
  - `data class LatestRow(val library: BaseItemDto, val items: List<BaseItemDto>)` and `data class HomeData(val resume: List<BaseItemDto>, val latest: List<LatestRow>)`.
  - `class LibraryRepository(api, connectivity, sessions)`:
    - `suspend fun libraries(): List<BaseItemDto>`: only `CollectionType` in `movies` or `tvshows`.
    - `suspend fun home(): HomeData`: resume plus latest for each library, fetched concurrently; empty rows are dropped.
    - `suspend fun page(libraryId: String, collectionType: String?, startIndex: Int, limit: Int = 50): ItemsResult`: `Movie` for movies, `Series` for tvshows.
    - `suspend fun item(id)`, `suspend fun seasons(seriesId)`, `suspend fun episodes(seriesId, seasonId)`.
  - `sealed interface Loadable<out T>` (`Loading`, `Ready(value)`, `Failed(message)`) in `ui/components/StatusViews.kt`, with `@Composable fun LoadableContent(state, onRetry, content)`.
  - `fun buildImageLoader(context: PlatformContext, http: HttpClient, dirs: AppDirs): ImageLoader`: memory cache 64 MB, disk cache 200 MB at `dirs.imageCache`, Ktor network fetcher.
  - `@Composable fun Poster(model: Any?, contentDescription: String, modifier)`: shows a placeholder box with the first letter of the title when there's no model or loading fails.
  - `fun posterModel(session: Session, item: BaseItemDto, widthPx: Int): String?`: `ApiUrls.image` with the item's own `Primary` tag, else `SeriesPrimaryImageTag` with `SeriesId`; `null` if neither.
  - `@Composable fun PosterCard(title: String, subtitle: String?, imageModel: Any?, progress: Float?, downloaded: Boolean, onClick)`: 2:3 poster, 150 dp wide, title on 1 line with ellipsis. Test tag `poster.<title>`.
  - `class HomeModel(repo, session, context)` with `val state: StateFlow<Loadable<HomeData>>` and `fun reload()`.
  - `@Composable fun HomeContent(state, posterModel: (BaseItemDto) -> Any?, onOpen: (BaseItemDto) -> Unit, onRetry)`:
    - Sections "Continue watching", then "Latest in <library name>", each a `LazyRow` with keys = item id.
  - Opening an item routes `Movie`→`Route.Movie`, `Series`→`Route.Series`, `Episode`→`Route.Player`.
  - The sidebar lists the libraries returned by `libraries()` between Home and Downloads.

- [ ] **Step 1:** Write the tests:
  - `LibraryRepositoryTest`: `librariesFiltersCollectionTypes`, `homeDropsEmptyRows`, `pageUsesItemTypePerCollection`, `unauthorizedSignsOut`, `networkErrorMarksOffline`.
  - `HomeModelTest`: `loadingThenReady`, `failureThenRetry`.
  - `HomeScreenUiTest`: `showsSections`, `clickOpensItem`, `errorShowsRetry`.
  - `PosterCardUiTest`: `longTitleIsEllipsized` (one line), `missingImageShowsInitial`, `progressBarShownWhenPartlyWatched`.
- [ ] **Step 2:** Run them. Expected: fail.
- [ ] **Step 3:** Implement. Set the image loader with `setSingletonImageLoaderFactory` inside `App`.
- [ ] **Step 4:** Run `./gradlew :shared:jvmTest`. Expected: pass.
- [ ] **Step 5 (manual):** Run against the dev server. Home shows "Latest in Movies" with 2 posters and "Latest in Shows" with 1. Post a `Sessions/Playing/Stopped` report at 20 s for Test Movie with `curl`, reload, and check that "Continue watching" shows it. The sidebar lists Movies and Shows. Server-side resizing is visible as small image responses in the server log.
- [ ] **Step 6:** Commit: `Add the home screen with posters and the library list`.

### Task 7: Library grid with paging

**Files:**
- Create in `shared/src/commonMain/kotlin/dev/jellyfinrust/client/ui/library/`: `LibraryModel.kt`, `LibraryScreen.kt`
- Test in `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/ui/library/`: `LibraryModelTest.kt`, `LibraryScreenUiTest.kt`

**Interfaces:**
- Consumes: `LibraryRepository.page`, `PosterCard`, `posterModel` (Task 6).
- Produces:
  - `data class LibraryState(val items: List<BaseItemDto>, val total: Int?, val loadingMore: Boolean, val error: String?)`.
  - `class LibraryModel(repo, libraryId, collectionType, context)`:
    - `val state`, `val gridState = LazyGridState()`
    - `fun loadMoreIfNeeded(lastVisibleIndex: Int)`: fetches the next page of 50 when within 15 of the end; at most one request in flight; stops when `items.size == total`.
    - `fun retry()`
  - `@Composable fun LibraryContent(name, state, gridState, posterModel, onOpen, onNearEnd: (Int) -> Unit, onRetry)`: `LazyVerticalGrid(GridCells.Adaptive(150.dp))`, keys = item id.

- [ ] **Step 1:** Write the tests:
  - `LibraryModelTest`:
    - `firstPageLoads`
    - `nearEndLoadsNextPage`: a fake with 120 items gives requests `0`, `50`, `100`.
    - `noDuplicateRequestsWhileLoading`
    - `stopsAtTotal`
    - `errorKeepsItemsAndRetries`
  - `LibraryScreenUiTest`: `scrollingToEndRequestsMore` (scroll to the last index, the callback receives an index ≥ 35), `showsEmptyState` ("This library is empty").
- [ ] **Step 2:** Run them. Expected: fail.
- [ ] **Step 3:** Implement. Track the last visible index with `snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }`.
- [ ] **Step 4:** Run `./gradlew :shared:jvmTest`. Expected: pass.
- [ ] **Step 5 (manual):** In the dev server, open Movies and Shows from the sidebar, and check that the grids show their items and open details routes (placeholder). For paging on real data, temporarily set the page size to 1 in a debug run, check that all items still appear as you scroll, then revert.
- [ ] **Step 6:** Commit: `Add the paged library grid`.

### Task 8: Movie and series details

**Files:**
- Create in `shared/src/commonMain/kotlin/dev/jellyfinrust/client/ui/details/`: `DetailsModel.kt`, `MovieDetailsScreen.kt`, `SeriesDetailsScreen.kt`, `DetailsParts.kt` (backdrop header, metadata line, overview)
- Test in `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/ui/details/`: `DetailsModelTest.kt`, `MovieDetailsUiTest.kt`, `SeriesDetailsUiTest.kt`, `FormattingTest.kt`

**Interfaces:**
- Consumes: `LibraryRepository.item/seasons/episodes` (Task 6).
- Produces:
  - `fun formatRuntime(ticks: Long?): String?` (`1h 52m`, `45m`, `null`), `fun formatPosition(ms: Long): String` (`12:31`, `1:02:03`), `fun episodeLabel(item): String` (`S1:E2 · Title`).
  - `class MovieDetailsModel(repo, itemId, context)` with `state: StateFlow<Loadable<BaseItemDto>>`.
  - `class SeriesDetailsModel(repo, seriesId, context)`:
    - `state: StateFlow<Loadable<SeriesData>>`, where `SeriesData(series, seasons, selectedSeasonId, episodes: Loadable<List<BaseItemDto>>)`
    - `fun selectSeason(id)`
  - `@Composable fun MovieDetailsContent(item, backdropModel, onPlay, downloadSlot: @Composable () -> Unit)`: the Play button reads "Resume 12:31" when `PlaybackPositionTicks > 0`, else "Play". Test tag `details.play`.
  - `@Composable fun SeriesDetailsContent(data, posterModel, onSelectSeason, onPlayEpisode, seriesDownloadSlot, seasonDownloadSlot, episodeDownloadSlot: @Composable (BaseItemDto) -> Unit)`: season tabs, then episode rows (thumbnail 160×90, label, runtime, overview limited to 2 lines). Test tags `season.<name>`, `episode.<id>`.
  - Play navigates to `Route.Player(itemId)`. The player screen is a placeholder until Task 10. The download slots stay empty until Task 13.

- [ ] **Step 1:** Write the tests:
  - `FormattingTest`: the exact strings above, including `null` and 0.
  - `DetailsModelTest`: `movieLoads`, `seriesSelectsFirstSeasonAndLoadsEpisodes`, `selectSeasonReloadsEpisodes`, `episodeFailureShowsRetry`.
  - `MovieDetailsUiTest`: `resumeLabelWhenPartlyWatched`, `missingOverviewAndYearRenders`.
  - `SeriesDetailsUiTest`: `switchingSeasonShowsItsEpisodes`, `clickEpisodePlays`.
- [ ] **Step 2:** Run them. Expected: fail.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run `./gradlew :shared:jvmTest`. Expected: pass.
- [ ] **Step 5 (manual):** Test Movie details show the overview, runtime "1m" and the backdrop or poster. Test Show has 2 season tabs; Season 02 shows 1 episode. Play goes to the placeholder; Back returns with the season tab kept.
- [ ] **Step 6:** Commit: `Add movie and series details`.
- [ ] **Step 7:** Review loop for Feature 3, then merge into `main`.

## Feature 4: Player (branch `feat/player`)

### Task 9: Bundled libmpv with JNA bindings

**Files:**
- Create: `desktopApp/mpv/mpv-sources.properties` (URL and SHA-256 per `macos-arm64`, `macos-x64`, `windows-x64`, `windows-arm64`), `desktopApp/mpv/prepare-mpv.sh`, `desktopApp/mpv/linux/Dockerfile`, `desktopApp/mpv/linux/bundle-libmpv.sh`
- Modify: `desktopApp/build.gradle.kts` (task `prepareMpv`, `appResourcesRootDir`), `shared/build.gradle.kts` (pass `jfr.mpv.dir` to `jvmTest`)
- Create in `shared/src/jvmMain/kotlin/dev/jellyfinrust/client/player/mpv/`: `MpvApi.kt`, `MpvLibraryLoader.kt`, `MpvConstants.kt`
- Test: `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/player/mpv/{MpvLibraryLoaderTest,MpvSmokeTest}.kt`, with a committed fixture `shared/src/jvmTest/resources/clip-2s.mp4` (2 s, 64×36 H.264 + AAC, under 30 KB, made with ffmpeg)

**Interfaces:**
- Produces:
  - `./gradlew :desktopApp:prepareMpv` stages the current OS/arch into `desktopApp/mpv-dist/<macos|windows|linux>-<arm64|x64>/`, which is git-ignored.
    - macOS: download, check SHA-256, extract the dylibs, `install_name_tool -add_rpath @loader_path` and delete every `/nix/store` rpath on each dylib, then `codesign --force -s -`.
    - Windows: extract `libmpv-2.dll`.
    - Linux: run `bundle-libmpv.sh` in Docker. It installs `libmpv2` in `debian:trixie`, copies `libmpv.so.2` plus its `ldd` dependencies minus the AppImage excludelist (glibc, libGL/EGL/GLX, libdrm, libgbm, X11/xcb, libasound, libpulse, libstdc++, libgcc_s), and `patchelf --set-rpath '$ORIGIN'` on each.
  - Compose `appResourcesRootDir = desktopApp/mpv-dist`, so the libraries land in `compose.application.resources.dir` for both `run` and packages.
  - `interface MpvApi : com.sun.jna.Library` mapping:
    - Core: `mpv_create`, `mpv_initialize`, `mpv_terminate_destroy`, `mpv_set_option_string`, `mpv_set_property_string`, `mpv_get_property_string`, `mpv_free`, `mpv_command` (`Array<String?>`, null-terminated via JNA `StringArray`), `mpv_command_string`.
    - Events: `mpv_observe_property`, `mpv_wait_event`, `mpv_wakeup`, `mpv_request_log_messages`, `mpv_error_string`.
    - Render: `mpv_render_context_create`, `mpv_render_context_set_update_callback`, `mpv_render_context_update`, `mpv_render_context_render`, `mpv_render_context_free`.
    - Structures: `MpvEvent(event_id: Int, error: Int, reply_userdata: Long, data: Pointer?)`, `MpvEventProperty(name: String, format: Int, data: Pointer?)`, `MpvEventEndFile(reason: Int, error: Int)`, `MpvRenderParam(type: Int, data: Pointer?)`.
  - `object MpvConstants`: event ids, formats, end-file reasons and render-param ids exactly as in mpv 0.36 `client.h`/`render.h`. These include `PROPERTY_CHANGE = 22`, `END_FILE = 7`, `FILE_LOADED = 8`, `SHUTDOWN = 1`, `FORMAT_DOUBLE = 5`, `FORMAT_FLAG = 3`, `FORMAT_INT64 = 4`, `FORMAT_STRING = 1`, `FORMAT_NONE = 0`, `RENDER_PARAM_API_TYPE = 1`, `SW_SIZE = 17`, `SW_FORMAT = 18`, `SW_STRIDE = 19`, `SW_POINTER = 20`, `RENDER_UPDATE_FRAME = 1`.
  - `object MpvLibraryLoader`:
    - `fun libraryFileName(osName: String): String`: `libmpv.dylib`, `libmpv-2.dll` or `libmpv.so.2`.
    - `fun searchDirs(): List<String>`: `compose.application.resources.dir`, then `jfr.mpv.dir`.
    - `fun load(): MpvApi`: loads by absolute path. Before loading, on macOS and Linux it calls libc `setlocale(LC_NUMERIC, "C")` (`LC_NUMERIC` is 4 on macOS, 1 on Linux). It throws `MpvUnavailableException(message)` when no directory has the file.

- [ ] **Step 1:** Write the tests:
  - `MpvLibraryLoaderTest`: `fileNamePerOs`, `missingDirsThrowUnavailable`.
  - `MpvSmokeTest` (skipped when `jfr.mpv.dir` has no library):
    - Create a handle with `vo=libmpv`, `ao=null`, `config=no`, and a `sw` render context.
    - Load `clip-2s.mp4`, wait for `FILE_LOADED` (5 s timeout), and render one 64×36 frame (`bgr0`, stride 256, a 64-byte-aligned JNA `Memory`).
    - Assert that at least one pixel is not black, and that `duration` reads ≈2.0.
- [ ] **Step 2:** Run `./gradlew :shared:jvmTest --tests '*Mpv*'`. Expected: fail to compile.
- [ ] **Step 3:** Implement the scripts, the Gradle wiring (`shared:jvmTest` depends on `:desktopApp:prepareMpv` and sets `jfr.mpv.dir`), and the binding.
- [ ] **Step 4:** Run `./gradlew :desktopApp:prepareMpv :shared:jvmTest --tests '*Mpv*'`. Expected: pass, with `desktopApp/mpv-dist/macos-arm64/libmpv.dylib` present and `otool -l` showing only the `@loader_path` rpath.
- [ ] **Step 5 (manual):** Run `bundle-libmpv.sh` in Docker for linux-arm64. Then run the smoke test in a clean `eclipse-temurin:21-jre` container (no libmpv installed) with the staged folder mounted and `jfr.mpv.dir` set. Expected: pass. Record the result in `desktopApp/mpv/README.md`.
- [ ] **Step 6:** Commit: `Bundle libmpv and add its JNA binding`.

### Task 10: Player engine, software video surface and player screen

**Files:**
- Modify: `shared/src/commonMain/kotlin/dev/jellyfinrust/client/playback/VideoPlayer.kt`
- Create in `shared/src/commonMain/kotlin/dev/jellyfinrust/client/`: `playback/PlaybackSourceResolver.kt`, `ui/player/PlayerModel.kt`, `ui/player/PlayerScreen.kt`
- Create in `shared/src/jvmMain/kotlin/dev/jellyfinrust/client/player/mpv/`: `MpvOptions.kt`, `MpvPlayer.kt`, `MpvStateReducer.kt`, `FrameGeometry.kt`, `SoftwareVideoRenderer.kt`, `MpvVideoSurface.kt`
- Modify: `platform/DesktopPlatformServices.kt` (`createVideoPlayer`, `VideoSurface`), Android and iOS `PlatformServices` (return `null`)
- Test in `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/`: `player/mpv/{MpvOptionsTest,MpvStateReducerTest,FrameGeometryTest,MpvPlayerTest}.kt`, `playback/PlaybackSourceResolverTest.kt`, `ui/player/{PlayerModelTest,PlayerScreenUiTest}.kt`

**Interfaces:**
- Consumes: `MpvApi`, `MpvLibraryLoader` (Task 9); `LibraryRepository.item`, `Session`, `ApiUrls` (Tasks 3–6).
- Produces:
  - `sealed interface PlaybackSource` with `Local(path: String)` and `Remote(url: String, headers: Map<String, String>)`; `data class ExternalSubtitle(uri: String, title: String?, language: String?)`.
  - `enum class PlayerStatus { Idle, Loading, Playing, Paused, Buffering, Ended, Error }`, `data class Track(id: Int, title: String?, language: String?, codec: String?, selected: Boolean, external: Boolean)` with `fun label(): String` (`title ?: language ?: "Track $id"`), and `data class PlayerState(status, positionMs, durationMs, volume = 100, muted = false, audioTracks, subtitleTracks, error: String? = null)`.
  - `interface VideoPlayer`:
    - `val state: StateFlow<PlayerState>`
    - `fun open(source: PlaybackSource, subtitles: List<ExternalSubtitle>, startPositionMs: Long)`
    - `fun setPaused(Boolean)`, `fun seekTo(ms: Long)`, `fun seekBy(deltaMs: Long)`
    - `fun setVolume(percent: Int)` (clamped 0..100), `fun setMuted(Boolean)`
    - `fun selectAudio(id: Int)`, `fun selectSubtitle(id: Int?)` (null means off)
    - `fun stop()`, `fun release()`
  - `fun mpvOptions(): List<Pair<String, String>>`: the Global Constraints list.
  - `fun remoteLoadOptions(source: Remote, startMs: Long): String`: the `loadfile` options string, `start=<s>,http-header-fields="Authorization: …"`.
  - `class MpvStateReducer`: `fun onProperty(state: PlayerState, name: String, value: Any?): PlayerState` for `time-pos`, `duration`, `pause`, `paused-for-cache`, `eof-reached`, `volume`, `mute`, plus `fun onTracks(state, tracks: List<Track>)` and `fun onEndFile(state, reason: Int, error: Int)`.
  - `class MpvPlayer(api: MpvApi) : VideoPlayer`:
    - One handle per player and one event thread.
    - Position changes are emitted at most every 250 ms.
    - On `track-list` change it reads `track-list/count` and `track-list/N/{id,type,title,lang,codec,selected,external}`.
    - `open` sends `loadfile`, then `sub-add <uri> auto <title> <lang>` for each subtitle after `FILE_LOADED`.
    - `release` frees the renderer, then calls `mpv_terminate_destroy`.
  - `fun fitInside(containerW: Int, containerH: Int, videoW: Int, videoH: Int): IntRect` (centred, aspect kept) and `fun renderSize(fitted: IntSize, videoW: Int, videoH: Int): IntSize` (the fitted size, never larger than the video, width rounded down to a multiple of 16, minimum 16×16).
  - `class SoftwareVideoRenderer(api, handle)`:
    - Its own thread, signalled by the update callback (the callback object is held in a field so it isn't garbage-collected).
    - Renders `bgr0` into a 64-byte-aligned JNA `Memory` with stride `align64(w*4)`.
    - Copies each frame into a new Skia `Image` (`ColorType.BGRA_8888`, `ColorAlphaType.OPAQUE`) and publishes it in `val frame: StateFlow<Image?>`, closing the previous one on replacement.
    - `fun setTargetSize(size: IntSize)`, `fun setVisible(Boolean)` (no rendering while hidden), `fun release()`.
  - `@Composable fun MpvVideoSurface(player: MpvPlayer, modifier)`: a black box. `onSizeChanged` goes to `renderSize(fitInside(...))`, and a `Canvas` draws the frame into the fitted rect with linear sampling.
  - `class PlaybackSourceResolver(repo: LibraryRepository, sessions: SessionRepository)`:
    - `suspend fun resolve(itemId: String): Resolved`, where `Resolved(item: BaseItemDto, source: PlaybackSource, subtitles: List<ExternalSubtitle>, startPositionMs: Long, mediaSourceId: String?)`.
    - Remote URL from `ApiUrls.stream`, header `Authorization`, external subtitles from the `MediaStreams` with `IsExternal`, start position from `UserData.PlaybackPositionTicks / 10_000`.
    - Task 14 extends it with local files.
  - `class PlayerModel(itemId, resolver, player: VideoPlayer?, context)`:
    - `val ui: StateFlow<PlayerUi>`, where `PlayerUi(title, player: PlayerState, controlsVisible, error)`
    - `fun onUserActivity()`: show the controls, hide them 3 s later while playing.
    - `fun togglePause()`, `fun seekBy(ms)`, `fun seekTo(ms)`, `fun volumeBy(delta)`, `fun close()`
    - A `null` player gives the error "Playback isn't supported on this device yet."
  - `@Composable fun PlayerContent(ui, surface: @Composable (Modifier) -> Unit, onTogglePause, onSeek, onClose)`: a minimal overlay with a title bar, a play/pause button, a seek `Slider` and the time `12:31 / 1:52:00`. Test tags `player.playPause`, `player.seek`, `player.time`.

- [ ] **Step 1:** Write the tests:
  - `MpvOptionsTest`: the exact option list; `remoteLoadOptions` quoting.
  - `MpvStateReducerTest`:
    - each property, with `time-pos` 12.5 → 12500 ms;
    - `paused-for-cache` → Buffering;
    - `eof-reached` → Ended;
    - end-file ERROR → `Error` with "Couldn't play this file.";
    - end-file EOF → Ended.
  - `FrameGeometryTest`:
    - 1920×1080 in a 1000×1000 container → rect (0,219,1000,781);
    - render size capped at 1280×720 for a 4K container;
    - width a multiple of 16;
    - minimum 16×16.
  - `MpvPlayerTest` (skipped without libmpv): open `clip-2s.mp4` with `ao=null`. Expected: the state reaches Playing, then Ended within 6 s; the duration is ≈2000 ms.
  - `PlaybackSourceResolverTest`: the remote URL and header, external subtitles mapped to URLs, the start position from ticks.
  - `PlayerModelTest`: `controlsHideAfter3s`, `activityShowsControls`, `nullPlayerShowsUnsupported`.
  - `PlayerScreenUiTest`: `showsTime`, `playPauseCallsBack`.
- [ ] **Step 2:** Run them. Expected: fail.
- [ ] **Step 3:** Implement, in this order: the reducer and geometry, then the player, then the renderer and surface, then the model and screen.
- [ ] **Step 4:** Run `./gradlew :shared:jvmTest`. Expected: pass.
- [ ] **Step 5 (manual):** Against the dev server, play Test Movie and Test Show S01E01 from details.
  - The video moves, audio plays, the seek slider jumps, pause works, and the controls hide after 3 s.
  - Resize the window: the picture stays sharp and centred.
  - Note the CPU of the `java` process from `top` while playing Perf Clip in a 1280×720 window.
- [ ] **Step 6:** Commit: `Add the libmpv player with a software video surface`.

### Task 11: Full player controls, tracks, fullscreen and playback reporting

**Files:**
- Create in `shared/src/commonMain/kotlin/dev/jellyfinrust/client/`: `ui/player/PlayerControls.kt`, `ui/player/PlayerKeys.kt`, `playback/PlaybackReporter.kt`, `playback/StartPosition.kt`
- Modify: `ui/player/PlayerModel.kt`, `ui/player/PlayerScreen.kt`, `ui/App.kt` (fullscreen state via a `WindowController` in `PlatformServices`)
- Test in `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/`: `ui/player/{PlayerKeysTest,PlayerControlsUiTest}.kt`, `playback/{PlaybackReporterTest,StartPositionTest}.kt`; extend `PlayerModelTest`

**Interfaces:**
- Consumes: `VideoPlayer`, `PlayerModel` (Task 10), `JellyfinApi.report*`, `PlaybackPositionDao`, `Connectivity` (Tasks 3–4).
- Produces:
  - `interface WindowController { val isFullscreen: StateFlow<Boolean>; fun setFullscreen(Boolean) }`, added to `PlatformServices`. On desktop it toggles `WindowPlacement.Fullscreen`.
  - `fun playerKeyAction(key: Key, isFullscreen: Boolean): PlayerAction?` with `sealed interface PlayerAction` members `TogglePause`, `SeekBy(ms)`, `VolumeBy(delta)`, `ToggleFullscreen`, `ExitFullscreen`, `Close`:
    - Space → TogglePause; ←/→ → SeekBy(∓10 000); ↑/↓ → VolumeBy(±5); F → ToggleFullscreen.
    - Esc → ExitFullscreen when fullscreen, else Close.
  - `@Composable fun PlayerControls(ui, onAction, onSeekTo, onSelectAudio, onSelectSubtitle, onVolume)` adds a volume slider and mute, an audio menu, a subtitle menu with "Off", and a fullscreen button. Test tags `player.audioMenu`, `player.subtitleMenu`, `player.fullscreen`, `player.volume`.
  - `fun chooseStartPositionMs(local: PlaybackPositionEntity?, server: UserItemDataDto?): Long`:
    - The local position wins when `local.updatedAt` is later than the server's `LastPlayedDate` (parsed as ISO-8601) or the server has no date.
    - Played (local or server, whichever wins) → 0.
    - Ticks ÷ 10 000.
  - `class PlaybackReporter(api, positions: PlaybackPositionDao, connectivity, clock: () -> Long, scope)`:
    - `fun begin(item: BaseItemDto, mediaSourceId: String?, storeLocally: Boolean)`
    - `fun progress(positionMs: Long, paused: Boolean)`
    - `fun end(positionMs: Long, durationMs: Long, ended: Boolean)`
    - Each playback uses a random `PlaySessionId`.
    - Server calls happen only while Online, and their failures are swallowed.
    - With `storeLocally`, a `PlaybackPositionEntity` is upserted on every progress and on end, with `played = ended || position ≥ 90% of the duration`, `synced = (server call succeeded)`, and `updatedAt = clock()`.
  - `PlayerModel` calls `progress` every 10 s while playing and `end` on close or Ended.

- [ ] **Step 1:** Write the tests:
  - `PlayerKeysTest`: every mapping, including Esc in both modes.
  - `PlayerControlsUiTest`: `subtitleMenuListsTracksAndOff`, `selectingAudioCallsBack`, `volumeSliderCallsBack`.
  - `StartPositionTest`: `localNewerWins`, `serverNewerWins`, `noServerDateLocalWins`, `playedStartsAtZero`, `nothingStartsAtZero`.
  - `PlaybackReporterTest` (fake API, in-memory DB, virtual time):
    - `reportsStartProgressStop`
    - `offlineSkipsServerButStoresLocally`
    - `serverFailureLeavesUnsynced`
    - `ninetyPercentIsPlayed`
    - `streamedItemsAreNotStoredLocally`
  - `PlayerModelTest` additions: `progressEvery10s`, `endReportedOnClose`.
- [ ] **Step 2:** Run them. Expected: fail.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run `./gradlew :shared:jvmTest`. Expected: pass.
- [ ] **Step 5 (manual):** Against the dev server, play Test Movie.
  - Switch the subtitle between the embedded track, the external `.en.srt` and Off; text appears and disappears.
  - Keys: Space, ←/→, ↑/↓, F and Esc all work.
  - Fullscreen fills the screen.
  - Close at 0:30, reopen: "Resume 0:30" shows, and playback starts near 0:30.
  - `GET /Users/{id}/Items/{itemId}` shows `PlaybackPositionTicks` ≈ 300 000 000.
- [ ] **Step 6:** Commit: `Add full player controls, tracks, fullscreen and playback reporting`.
- [ ] **Step 7:** Review loop for Feature 4, then merge into `main`.

## Feature 5: Downloads (branch `feat/downloads`)

### Task 12: Download manager

**Files:**
- Create in `shared/src/commonMain/kotlin/dev/jellyfinrust/client/download/`: `DownloadTransfer.kt`, `DownloadManager.kt`, `DownloadAssets.kt` (posters and subtitles)
- Modify: `AppGraph.kt` (build and `start()` the manager; on session change, `onSessionChanged`)
- Test in `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/download/`: `{DownloadTransferTest,DownloadManagerTest}.kt`, plus `testing/RangeServer.kt` (a MockEngine handler serving a byte array with `Range` support and fault injection)

**Interfaces:**
- Consumes: `AppDirs`, `freeBytes`, the DAOs and `DownloadState`, `Session`, `SessionRepository` (Task 4); `JellyfinApi.item/episodes/seasons`, `ApiUrls`, `ApiJson`, `authorizationHeader` (Task 3).
- Produces:
  - `sealed class TransferException : Exception` with `SizeMismatch(expected, actual)`, `Http(status)`, `NotFound`, `UnknownSize`, `DiskWrite(cause)`.
  - `class DownloadTransfer(http: HttpClient, fs: FileSystem = SystemFileSystem, bufferSize: Int = 65_536)`:
    - `suspend fun run(url: String, headers: Map<String, String>, part: Path, expectedBytes: Long?, onProgress: suspend (Long) -> Unit): Long`
    - Sends `Range: bytes=<existing>-` when `part` exists with size > 0.
    - A `206` appends.
    - A `200` truncates and writes from 0.
    - A `416` with an existing size equal to the expected size counts as complete.
    - The total is `expectedBytes ?: Content-Range total ?: Content-Length (+existing for 206)`; when there is no total → `UnknownSize`.
    - When the body ends, the file size must equal the total, else `SizeMismatch`.
    - Write `IOException`s become `DiskWrite`.
  - `class DownloadManager(scope, dao: DownloadDao, containers: OfflineContainerDao, api: JellyfinApi, transfer: DownloadTransfer, assets: DownloadAssets, dirs: AppDirs, fs: FileSystem, freeBytes: (Path) -> Long, session: StateFlow<Session?>, clock: () -> Long, retryDelaysMs: List<Long> = listOf(2_000, 10_000, 30_000), progressIntervalMs: Long = 500)`:
    - Observation: `fun downloads(): Flow<List<DownloadEntity>>` (the current user's), `fun observe(itemId): Flow<DownloadEntity?>`.
    - Requests:
      - `suspend fun requestItem(itemId: String)` (Movie or Episode)
      - `suspend fun requestSeason(seriesId, seasonId)`
      - `suspend fun requestSeries(seriesId)`
      - Already `Done` or `Queued`/`Downloading` items are skipped.
      - `OfflineContainerEntity` rows are written for the series and the season.
      - `sortKey = parentIndex * 10_000 + index`.
      - `metadataJson` is the DTO without `MediaSources` but with the external-subtitle stream list kept in a `subtitles` field of a wrapper `StoredItem(item: BaseItemDto, mediaSourceId, subtitles: List<MediaStream>)`.
    - Control: `suspend fun pause(itemId)`, `suspend fun resume(itemId)` (also for Failed), `suspend fun delete(itemId)` (cancel, delete the folder and the row; delete a container row that has no episodes left), `suspend fun deleteSeries(seriesId)`.
    - Lookup: `suspend fun localMedia(itemId): LocalMedia?` with `LocalMedia(path: String, item: BaseItemDto, subtitles: List<ExternalSubtitle>)`. Only for `Done` rows whose file exists; if the file is missing, the row is reset to `Failed("File is missing")`.
    - `fun start()`: `resetDownloading()`, then the worker loop.
    - `fun onSessionChanged()`: cancels the running transfer and resets it to `Queued`. The worker only picks up rows of the current session.
  - Worker per row:
    1. `api.item`, then pick `MediaSources[0]` and keep its `Size`.
    2. Free space: `freeBytes(dirs.root) < expected - downloaded + 500 MB` → `Failed("Not enough space")`.
    3. Run the transfer with the progress throttle (500 ms).
    4. Atomic move `.part` → final.
    5. `assets.fetch(stored)` saves posters and subtitles. Asset failures are logged and don't fail the download.
    6. `Done`.
    - Errors: `ApiException.Network`/timeout retry with the delays, then `Failed("Network error")`; `NotFound` → `Failed("Removed from the server")`; `DiskWrite` → `Failed("Couldn't write the file. Is the disk full?")`; `SizeMismatch` → delete the part and `Failed("Download was incomplete")`.
  - `class DownloadAssets(http, dirs, fs)` with `suspend fun fetch(session: Session, stored: StoredItem, seriesId: String?)`:
    - Item poster (`fillWidth=300`) → `imageFile(itemId)`.
    - Series poster → `imageFile(seriesId)`.
    - Season poster → `imageFile(seasonId)`.
    - External subtitles → `subtitleFile(itemId, index, ApiUrls.subtitleFormat(codec))`.

- [ ] **Step 1:** Write `DownloadTransferTest` against `RangeServer`:
  - `freshDownload`
  - `resumesWithRange`: 40% pre-written; the request has `Range: bytes=<n>-`; the result equals the source.
  - `serverIgnoresRangeRestarts`: answers 200, and the final file equals the source with no duplication.
  - `droppedConnectionThrowsAndKeepsPart`: the server cuts at 50%; the part file holds the bytes so far.
  - `sizeMismatch`
  - `unknownSizeFails`
  - `rangeNotSatisfiableWhenComplete`
  - `diskWriteError`: a fake `FileSystem` sink throws.
- [ ] **Step 2:** Write `DownloadManagerTest` (in-memory DB, `RangeServer`, virtual time, temp dir from `SystemTemporaryDirectory`):
  - `movieDownloadsToFinalPathAndDone`
  - `seriesQueuesAllEpisodesOnceInOrder`: request the series twice; there are 3 rows.
  - `oneAtATime`
  - `pauseKeepsPartAndResumeContinues`: the second request has `Range`.
  - `restartRecoversDownloading`: a row is in Downloading at start, then becomes Done.
  - `networkErrorRetriesThenFails`: three delays observed.
  - `notFoundFailsImmediately`
  - `notEnoughSpace`
  - `deleteRemovesFilesAndEmptyContainers`
  - `missingFileIsNotLocal`
  - `progressThrottled`: at most 3 DB progress writes over 1 s.
  - `signOutStopsTransfer`
  - `otherUserDoesNotSeeDownloads`
  - `partialFileNeverLocal`: `localMedia` is null while Downloading or Paused.
- [ ] **Step 3:** Run them. Expected: fail.
- [ ] **Step 4:** Implement.
- [ ] **Step 5:** Run `./gradlew :shared:jvmTest`. Expected: pass.
- [ ] **Step 6 (manual):** There is no UI yet, so use the `LiveServerTest` pattern. Add a `-Pjfr.liveServer` test that downloads Test Show into a temp root, and check with `ls -la` that `downloads/<id>/media.mp4` exists for 3 episodes, the sizes match `MediaSources.Size`, and the posters exist.
- [ ] **Step 7:** Commit: `Add the download manager`.

### Task 13: Download buttons and Downloads screen

**Files:**
- Create in `shared/src/commonMain/kotlin/dev/jellyfinrust/client/ui/`: `components/DownloadButton.kt`, `downloads/DownloadsModel.kt`, `downloads/DownloadsScreen.kt`
- Modify: `ui/details/*` (fill the download slots), `ui/components/Sidebar.kt` (an active-download count badge), `ui/components/PosterCard.kt` callers (pass `downloaded`)
- Test in `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/ui/`: `components/DownloadButtonUiTest.kt`, `downloads/{DownloadsModelTest,DownloadsScreenUiTest}.kt`

**Interfaces:**
- Consumes: `DownloadManager` (Task 12).
- Produces:
  - `@Composable fun DownloadButton(entity: DownloadEntity?, onDownload, onPause, onResume, onDelete, compact: Boolean = false)`:
    - `null` → "Download"
    - Queued → "Queued" with a cancel ✕
    - Downloading → "45%" with a progress ring, plus pause and ✕
    - Paused → "Paused 45%" with resume and ✕
    - Done → "Downloaded" with delete
    - Failed → the error text with "Retry" and ✕
    - Test tag `download.<itemId>`.
  - `@Composable fun GroupDownloadButton(label: String, entities: List<DownloadEntity>, total: Int, onDownloadAll, onDeleteAll)`, for "Download season" / "Download series":
    - Shows `k/n downloaded` when partial, or "Delete downloads" when complete.
  - `class DownloadsModel(manager, containers: OfflineContainerDao, sessions, context)` with `val state: StateFlow<DownloadsState>`:
    - `DownloadsState(active: List<DownloadEntity>, movies: List<DownloadEntity>, series: List<SeriesGroup>)`
    - `SeriesGroup(container: OfflineContainerEntity, seasons: List<SeasonGroup(container, episodes)>)`
    - Sorted by `sortKey`.
  - `@Composable fun DownloadsContent(state, localPoster: (itemId) -> Any?, onPlay(itemId), onPause, onResume, onDelete, onDeleteSeries)`:
    - An "In progress" section with progress bars, then "Movies", then "Shows" (expandable series → seasons → episodes).
    - Empty state: "Nothing downloaded yet. Use Download on a movie or series."
  - The sidebar shows "Downloads" with a count of Queued + Downloading rows when it's greater than 0.

- [ ] **Step 1:** Write the tests:
  - `DownloadButtonUiTest`: one test per state checking the label and that the right callback fires.
  - `DownloadsModelTest`: `groupsSeriesAndSeasonsSorted`, `activeSectionHoldsQueuedDownloadingPausedFailed`.
  - `DownloadsScreenUiTest`: `emptyState`, `expandSeriesShowsEpisodes`, `deleteSeriesCallsBack`.
- [ ] **Step 2:** Run them. Expected: fail.
- [ ] **Step 3:** Implement. Local posters use `"file://" + dirs.imageFile(id)` when the file exists, else the remote model.
- [ ] **Step 4:** Run `./gradlew :shared:jvmTest`. Expected: pass.
- [ ] **Step 5 (manual):** Against the dev server:
  - Download Test Movie: the button goes Queued → % → Downloaded, and the sidebar badge counts.
  - "Download series" on Test Show gives 3 episodes in order on the Downloads screen.
  - Pause an episode mid-way, quit the app, relaunch, and resume it: it completes. `ls` shows no leftover `.part` files.
  - Delete the series: the files are gone.
- [ ] **Step 6:** Commit: `Add download buttons and the Downloads screen`.
- [ ] **Step 7:** Review loop for Feature 5, then merge into `main`.

## Feature 6: Offline playback (branch `feat/offline`)

### Task 14: Local-first playback, offline mode and progress sync

**Files:**
- Create in `shared/src/commonMain/kotlin/dev/jellyfinrust/client/`: `playback/ProgressSync.kt`, `ui/components/OfflineBanner.kt`
- Modify: `playback/PlaybackSourceResolver.kt`, `ui/App.kt`, `ui/components/Sidebar.kt`, `ui/home/HomeScreen.kt`, `ui/library/LibraryScreen.kt`, `ui/details/*`, `AppGraph.kt`, `desktopApp/.../Main.kt`
- Test in `shared/src/jvmTest/kotlin/dev/jellyfinrust/client/`: `playback/{PlaybackSourceResolverTest,ProgressSyncTest}.kt` (extend), `ui/OfflineUiTest.kt`

**Interfaces:**
- Consumes: `DownloadManager.localMedia` (Task 12), `chooseStartPositionMs`, `PlaybackReporter` (Task 11), `Connectivity` (Task 4).
- Produces:
  - `PlaybackSourceResolver(repo, sessions, downloads: DownloadManager, positions: PlaybackPositionDao, connectivity)`:
    - `resolve` returns `Local` when `localMedia` is non-null, whether online or offline. The item comes from local metadata; its `UserData` is refreshed from the server only when Online, and failures are ignored.
    - The start position uses `chooseStartPositionMs`.
    - Not local and Offline → throws `NotAvailableOffline` (message "This isn't downloaded, and the server can't be reached.").
    - `Resolved` gains `isLocal: Boolean`, which the reporter uses as `storeLocally`.
  - `class ProgressSync(api, positions: PlaybackPositionDao, connectivity, scope)`:
    - `fun start()`: on each transition to Online, `syncNow()`.
    - `suspend fun syncNow()`: for each unsynced row, `api.item(id).UserData.LastPlayedDate`.
      - If it's older than `updatedAt` (or missing): `reportStopped` with `PositionTicks` = the row's ticks, or `RunTimeTicks` when `played`.
      - Then `markSynced`.
      - Errors leave the row unsynced.
  - Offline UI:
    - `OfflineBanner` reads "Offline — showing downloads" with a "Retry" button that calls `connectivity.reportFailure()`. Test tag `offline.banner`.
    - The sidebar shows Downloads only while Offline.
    - If the current route needs the server while Offline (Home, Library, Movie, Series), `App` shows the banner and an "Available offline" shortcut to Downloads. Downloads and Player keep working.
    - At startup with a stored session and Offline, `App` opens on Downloads.
  - Details screens: when an item is `Done`, Play uses the local file (through the resolver) and the details show "Downloaded · plays offline".

- [ ] **Step 1:** Write the tests:
  - `PlaybackSourceResolverTest` additions:
    - `downloadedPlaysLocallyWhenOnline`
    - `downloadedPlaysLocallyWhenOffline`
    - `notDownloadedOfflineThrows`
    - `localSubtitlesUseFilePaths`
    - `startPositionPrefersNewerLocal`
  - `ProgressSyncTest`:
    - `syncsWhenServerOlder`
    - `skipsWhenServerNewer`
    - `playedSendsRuntime`
    - `failureKeepsUnsynced`
    - `runsOnTransitionToOnline`
  - `OfflineUiTest`:
    - `startupOfflineOpensDownloads`
    - `bannerShownWhileOffline`
    - `sidebarOnlyDownloadsWhileOffline`
    - `backOnlineRestoresNavigation`
    - `otherUsersDownloadsHidden`
- [ ] **Step 2:** Run them. Expected: fail.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run `./gradlew :shared:jvmTest`. Expected: pass.
- [ ] **Step 5 (manual):**
  - With Test Movie and Test Show downloaded, stop the dev server. The app shows the offline banner within 5 s of the next request, or immediately at relaunch, and opens on Downloads.
  - Test Movie plays from the local file, with the external subtitle available. Watch to 0:40 and close.
  - Restart the server, click Retry: the banner disappears. Within seconds, `GET /Users/{id}/Items/{movieId}` shows the position ≈ 0:40.
  - With the server running, play a downloaded episode, and check with `lsof -p <pid> | grep media.mp4` that the local file is open.
- [ ] **Step 6:** Commit: `Play downloads locally and add offline mode with progress sync`.
- [ ] **Step 7:** Review loop for Feature 6, then merge into `main`.

## Feature 7: Packaging and CI (branch `feat/packaging`)

### Task 15: Bundled packages, CI workflow and performance baseline

**Files:**
- Modify: `desktopApp/build.gradle.kts` (`nativeDistributions`), `CLAUDE.md`
- Create: `desktopApp/icons/icon.icns`, `icon.ico`, `icon.png` (a simple generated play-button icon), `.github/workflows/ci.yml`, `docs/performance.md`, `README.md`

**Interfaces:**
- Produces:
  - `nativeDistributions`:
    - `targetFormats(Dmg, Msi, Deb)`; `packageName = "Jellyfin Rust"`; `packageVersion = AppInfo.VERSION` (read from `gradle.properties` `app.version=1.0.0`)
    - `modules("java.sql", "jdk.unsupported", "java.naming")` (verified with `suggestRuntimeModules`)
    - `jvmArgs("-XX:+UseSerialGC", "-Xmx512m")`
    - macOS `bundleID = "dev.jellyfinrust.client"`, Windows `upgradeUuid` (a fixed UUID), Linux `packageName = "jellyfin-rust"`
    - `javaHome` set to the JDK 21 toolchain's path.
    - If Compose 1.13's DSL offers AppCDS, enable it for release builds; otherwise leave it out and say so in `docs/performance.md`.
  - CI (`.github/workflows/ci.yml`):
    - Job `test` (macos-15): `./gradlew :shared:jvmTest :androidApp:assembleDebug :shared:compileKotlinIosSimulatorArm64`.
    - Job `package` (matrix macos-15, windows-latest, ubuntu-24.04): `./gradlew :desktopApp:prepareMpv :shared:jvmTest --tests '*Mpv*' :desktopApp:packageDistributionForCurrentOS`, then upload `desktopApp/build/compose/binaries` as artifacts.

- [ ] **Step 1:** Configure `nativeDistributions`. Run `./gradlew :desktopApp:suggestRuntimeModules` and adopt its list.
- [ ] **Step 2:** Run `./gradlew :desktopApp:packageDmg`. Expected: a `.dmg` under `desktopApp/build/compose/binaries/main/dmg/`.
- [ ] **Step 3 (manual):**
  - Mount the dmg, copy the app to a scratch folder, and confirm with `find` that it contains `libmpv.dylib` and a runtime.
  - Run `DYLD_PRINT_LIBRARIES=1` once to confirm that no library loads from `/opt/homebrew` or `/Applications/VLC.app`.
  - Launch it, sign in to the dev server, and play Test Movie. Then play a downloaded episode with the server stopped.
- [ ] **Step 4:** Write `.github/workflows/ci.yml`. Validate it with `actionlint` if available (via Docker `rhysd/actionlint`).
- [ ] **Step 5 (manual):** Measure on this Mac and write `docs/performance.md`:
  - time from launch to Home (stopwatch from `open` to the first frame, 3 runs, median);
  - RSS on Home and while playing Perf Clip in a 1280×720 window (`ps -o rss`);
  - CPU of the app process while playing (`top -l 5`);
  - mpv's `frame-drop-count` and `decoder-frame-drop-count` after 60 s (logged by the player at Ended).
  - Expected: 0 dropped frames.
- [ ] **Step 6:** Write `README.md` (what it is, how to build, run and package, where the downloads live, licences: the app plus the LGPL libmpv and FFmpeg notices) and update `CLAUDE.md`'s Commands section.
- [ ] **Step 7:** Commit: `Package the desktop app with its runtime and libmpv, and add CI`.
- [ ] **Step 8:** Review loop for Feature 7, then merge into `main`. Finish with a whole-branch review of `main` from the first commit, and fix the findings.
