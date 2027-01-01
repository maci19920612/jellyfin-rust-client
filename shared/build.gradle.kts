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
        // Robolectric runs the Android player on the JVM: :shared:testAndroidHostTest.
        withHostTest { isIncludeAndroidResources = true }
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
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
            implementation(libs.robolectric)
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
