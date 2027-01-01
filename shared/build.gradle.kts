import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidMultiplatformLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinxSerialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

/** Where [prepareIosMpv] puts libmpv's frameworks: one folder per SDK, as Xcode names them. Git-ignored. */
val iosMpvDist = rootProject.layout.projectDirectory.dir("iosApp/mpv-dist")

kotlin {
    jvmToolchain(21)
    compilerOptions {
        // Room's generated database constructor is an expect/actual object.
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    listOf(
        iosArm64(),
        iosSimulatorArm64(),
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "Shared"
            isStatic = true // so the app's own link step links Mpv.framework (iosApp.xcodeproj)
        }
        val mpvFrameworks = iosMpvDist.dir(if (iosTarget.name == "iosArm64") "iphoneos" else "iphonesimulator").asFile
        iosTarget.compilations.getByName("main").cinterops.create("mpv") {
            includeDirs(File(mpvFrameworks, "Mpv.framework/Headers"))
        }
        iosTarget.binaries.getTest("DEBUG").linkerOpts("-F", mpvFrameworks.path, "-framework", "Mpv", "-rpath", mpvFrameworks.path)
    }

    jvm()

    android {
        namespace = "dev.jellyfinrust.client.shared"
        compileSdk {
            version = release(libs.versions.android.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
            }
        }
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget = JvmTarget.JVM_17
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.kotlinx.datetime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.material.icons.core)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.io.core)
            api(libs.ktor.client.core) // AppGraph exposes HttpClient
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)
            implementation(libs.room.runtime)
            implementation(libs.sqlite.bundled)
            implementation(libs.coil.compose)
            implementation(libs.coil.network.ktor)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.ktor.client.okhttp)
            implementation(libs.media3.exoplayer)
            implementation(libs.media3.hls)
            implementation(libs.media3.session) // the media notification and lock-screen controls
            implementation(libs.media3.ui)
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        iosTest.dependencies {
            implementation(libs.ktor.server.cio) // something to download from: URLSession takes no mock
        }
        jvmMain.dependencies {
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.ktor.client.okhttp)
            implementation(libs.jna)
        }
        jvmTest.dependencies {
            implementation(libs.compose.ui.test)
        }
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    listOf("kspJvm", "kspAndroid", "kspIosArm64", "kspIosSimulatorArm64").forEach {
        add(it, libs.room.compiler)
    }
}

// Downloads libmpv for iOS (SHA-256 checked); the cinterop reads its headers, Xcode links and embeds it.
val prepareIosMpv = tasks.register<Exec>("prepareIosMpv") {
    group = "build"
    description = "Stages the bundled libmpv frameworks for iOS into iosApp/mpv-dist/."
    val script = rootProject.layout.projectDirectory.file("iosApp/mpv/prepare-ios-mpv.sh")
    inputs.file(script)
    outputs.dir(iosMpvDist)
    commandLine("bash", script.asFile.absolutePath, iosMpvDist.asFile.absolutePath, layout.buildDirectory.dir("mpv-downloads").get().asFile.absolutePath)
}
tasks.withType<org.jetbrains.kotlin.gradle.tasks.CInteropProcess>().configureEach { dependsOn(prepareIosMpv) }

// iosTest plays the same clip as the desktop tests, inside the simulator.
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    environment("SIMCTL_CHILD_JFR_TEST_CLIP", layout.projectDirectory.file("src/jvmTest/resources/clip-2s.mp4").asFile.absolutePath)
}

// The libmpv tests load the copy :desktopApp:prepareMpv stages for this machine (mpv-dist/<os>-<arch>).
// :shared:jvmTest doesn't stage it (that downloads archives, or needs Docker on Linux and bash on
// Windows): its libmpv tests skip when nothing is staged. :shared:mpvTest stages it and runs them,
// failing instead of skipping without it. -Pjfr.mpvDir=<folder> uses a copy staged elsewhere (for
// example a Linux bundle in a container) and skips prepareMpv.
val mpvPlatform: String = run {
    val os = System.getProperty("os.name").lowercase()
    val osPart = if (os.startsWith("mac")) "macos" else if (os.startsWith("windows")) "windows" else "linux"
    val archPart = if (System.getProperty("os.arch").lowercase() in setOf("aarch64", "arm64")) "arm64" else "x64"
    "$osPart-$archPart"
}
val stagedMpvElsewhere: String? = providers.gradleProperty("jfr.mpvDir").orNull
val stagedMpvDir: String =
    stagedMpvElsewhere ?: rootProject.layout.projectDirectory.dir("desktopApp/mpv-dist/$mpvPlatform").asFile.absolutePath

// How many JVMs run jvmTest's classes side by side. Each takes a few hundred MB, and UI tests that wait at most a second for
// the screen fail on a crowded machine, so only half the cores are used, and three at most. -Pjfr.testForks=<n> sets it.
val testForks: Int = providers.gradleProperty("jfr.testForks").orNull?.toInt()
    ?: (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 3)

val jvmTestTask = tasks.named<Test>("jvmTest") {
    maxParallelForks = testForks
    systemProperty("jfr.mpv.dir", stagedMpvDir)
    if (stagedMpvElsewhere == null) mustRunAfter(":desktopApp:prepareMpv")
}

tasks.register<Test>("mpvTest") {
    group = "verification"
    description = "Stages libmpv and runs the libmpv tests against it; they fail, not skip, without it."
    if (stagedMpvElsewhere == null) dependsOn(":desktopApp:prepareMpv")
    testClassesDirs = jvmTestTask.get().testClassesDirs
    classpath = jvmTestTask.get().classpath
    filter { includeTestsMatching("dev.jellyfinrust.client.player.mpv.*") }
    systemProperty("jfr.mpv.dir", stagedMpvDir)
    systemProperty("jfr.mpv.required", "true")
}

// Another libmpv means running its tests again, not taking the result from the build cache.
tasks.withType<Test>().configureEach {
    inputs.files(fileTree(stagedMpvDir)).withPropertyName("stagedMpv").withPathSensitivity(PathSensitivity.RELATIVE)
}

// A failed test's whole message and causes belong in the log: when libmpv doesn't load, they name the library.
tasks.withType<Test>().configureEach {
    testLogging { exceptionFormat = TestExceptionFormat.FULL }
}

// Live-server tests run only with -Pjfr.liveServer=http://127.0.0.1:8150 (see scripts/dev-server.sh).
tasks.withType<Test>().configureEach {
    providers.gradleProperty("jfr.liveServer").orNull?.let { systemProperty("jfr.liveServer", it) }
}

// Keep macOS test worker JVMs in agent mode so AWT/Swing init does not pop a Dock icon or steal window focus,
// while preserving non-headless cursor/clipboard/Swing behavior (ignored on Linux and Windows).
tasks.withType<Test>().configureEach {
    systemProperty("apple.awt.UIElement", "true")
}

/** Generates `APP_VERSION` from `app.version` in gradle.properties so the version lives in one place. */
abstract class GenerateAppVersionTask : DefaultTask() {
    @get:Input
    abstract val appVersion: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val escaped = appVersion.get().replace("\\", "\\\\").replace("\"", "\\\"")
        val content = """
            |package dev.jellyfinrust.client
            |
            |/** Generated from `app.version` in gradle.properties; do not edit. */
            |internal const val APP_VERSION = "$escaped"
            |
        """.trimMargin()
        val file = outputDir.get().file("dev/jellyfinrust/client/AppVersion.kt").asFile
        file.parentFile.mkdirs()
        if (!file.exists() || file.readText() != content) {
            file.writeText(content)
        }
    }
}

/** Writes the git short commit and dirty flag to a resource file so a new commit doesn't recompile Kotlin. */
abstract class GenerateBuildInfoTask : DefaultTask() {
    @get:Input
    @get:Optional
    abstract val commitOverride: Property<String>

    @get:Input
    @get:Optional
    abstract val dirtyOverride: Property<String>

    @get:Internal
    abstract val repoDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    init {
        // Git HEAD and working-tree status change outside Gradle's file inputs.
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun generate() {
        val dir = repoDir.get().asFile
        // A file, not a folder, in a worktree. Without either, git would name a commit of a repository around this folder.
        val hasGit = dir.resolve(".git").exists()
        val commit = commitOverride.orNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: (if (hasGit) runGit(dir, "rev-parse", "--short", "HEAD") else null)?.takeIf { it.isNotEmpty() }
            ?: "unknown"
        val dirty = when (dirtyOverride.orNull?.trim()?.lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> hasGit && commit != "unknown" && runGit(dir, "status", "--porcelain")?.isNotEmpty() == true
        }
        val content = "commit=$commit\ndirty=$dirty\n"
        val file = outputDir.get().file("build-info.properties").asFile
        file.parentFile.mkdirs()
        if (!file.exists() || file.readText() != content) {
            file.writeText(content)
        }
    }

    private fun runGit(dir: File, vararg args: String): String? = try {
        val process = ProcessBuilder(listOf("git", "--no-optional-locks") + args) // no lock that a git command run meanwhile would fail on
            .directory(dir)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        val output = process.inputStream.bufferedReader().readText().trim()
        if (process.waitFor() == 0) output else null
    } catch (_: Exception) {
        null
    }
}

val generateAppVersion = tasks.register<GenerateAppVersionTask>("generateAppVersion") {
    group = "build"
    description = "Generates APP_VERSION from app.version in gradle.properties."
    appVersion.set(providers.gradleProperty("app.version"))
    outputDir.set(layout.buildDirectory.dir("generated/appVersion/kotlin"))
}

val generateBuildInfo = tasks.register<GenerateBuildInfoTask>("generateBuildInfo") {
    group = "build"
    description = "Writes the git commit and dirty flag to build-info.properties without recompiling Kotlin."
    commitOverride.set(providers.environmentVariable("APP_BUILD_COMMIT"))
    dirtyOverride.set(providers.environmentVariable("APP_BUILD_DIRTY"))
    repoDir.set(rootProject.layout.projectDirectory)
    outputDir.set(layout.buildDirectory.dir("generated/buildInfo/resources"))
}

kotlin.sourceSets.commonMain.configure {
    kotlin.srcDir(generateAppVersion.map { it.outputDir })
}
kotlin.sourceSets.named("jvmMain").configure {
    resources.srcDir(generateBuildInfo.map { it.outputDir })
}
kotlin.sourceSets.named("androidMain").configure {
    resources.srcDir(generateBuildInfo.map { it.outputDir })
}

// Another commit alone is no reason to run the tests again. A missing file still is.
normalization {
    runtimeClasspath {
        properties("build-info.properties") {
            ignoreProperty("commit")
            ignoreProperty("dirty")
        }
    }
}
