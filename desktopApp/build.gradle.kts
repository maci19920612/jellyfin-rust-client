import org.jetbrains.compose.desktop.application.dsl.AotMode
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(projects.shared)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.swing)
}

/** `<os>-<arch>` of this machine, the folder name Compose uses for platform-specific app resources. */
val mpvPlatform: String = run {
    val os = System.getProperty("os.name").lowercase()
    val osPart = when {
        os.startsWith("mac") -> "macos"
        os.startsWith("windows") -> "windows"
        else -> "linux"
    }
    val archPart = when (val arch = System.getProperty("os.arch").lowercase()) {
        "aarch64", "arm64" -> "arm64"
        "x86_64", "amd64" -> "x64"
        else -> error("Unsupported architecture for the bundled libmpv: $arch")
    }
    "$osPart-$archPart"
}
val mpvDist = layout.projectDirectory.dir("mpv-dist")

// Downloads the pinned libmpv (SHA-256 checked) and stages it into mpv-dist/<os>-<arch>/ (git-ignored).
// Needs bash (on Windows: Git Bash); Linux builds it in Docker. See mpv/prepare-mpv.sh.
val prepareMpv = tasks.register<Exec>("prepareMpv") {
    group = "build"
    description = "Stages the bundled libmpv for this OS and architecture into mpv-dist/."
    val script = layout.projectDirectory.file("mpv/prepare-mpv.sh")
    inputs.file(script)
    inputs.file(layout.projectDirectory.file("mpv/mpv-sources.properties"))
    inputs.dir(layout.projectDirectory.dir("mpv/linux"))
    outputs.dir(mpvDist.dir(mpvPlatform))
    commandLine(
        "bash", script.asFile.absolutePath, mpvPlatform, mpvDist.asFile.absolutePath,
        layout.buildDirectory.dir("mpv-downloads").get().asFile.absolutePath,
    )
}

compose.desktop {
    application {
        mainClass = "dev.jellyfinrust.client.desktop.MainKt"
        // Package with the JDK 21 toolchain: it has jpackage, and its jlink trims the bundled runtime.
        javaHome = javaToolchains.launcherFor {
            languageVersion = JavaLanguageVersion.of(21)
        }.get().metadata.installationPath.asFile.absolutePath

        // Small heap and the serial collector: the app's data is small, and low-end machines have few cores.
        jvmArgs("-XX:+UseSerialGC", "-Xmx512m")

        nativeDistributions {
            // mpv-dist/<os>-<arch>/ lands in compose.application.resources.dir, for `run` and packages alike.
            appResourcesRootDir.set(mpvDist)
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Jellyfin Rust"
            packageVersion = providers.gradleProperty("app.version").get()
            description = "Native client for Jellyfin-compatible media servers"
            vendor = "Jellyfin Rust"
            // From `./gradlew :desktopApp:suggestRuntimeModules` (re-run it when dependencies change),
            // plus jdk.crypto.ec, which TLS to servers with elliptic-curve certificates needs on JDK 21.
            modules("java.instrument", "java.management", "jdk.unsupported", "jdk.crypto.ec")
            macOS {
                bundleID = "dev.jellyfinrust.client"
                iconFile = project.file("icons/icon.icns")
            }
            windows {
                // Fixed for the app's lifetime: it lets a newer MSI replace an installed one.
                upgradeUuid = "c0b37837-4a2d-4d76-aa45-e651a98e4d47"
                menuGroup = "Jellyfin Rust"
                iconFile = project.file("icons/icon.ico")
            }
            linux {
                // Debian package names must be lowercase without spaces.
                packageName = "jellyfin-rust"
                iconFile = project.file("icons/icon.png")
            }
        }

        // Release packages ship a class-data archive the JVM builds on first launch, so later
        // launches start faster (compose's AppCDS support; see docs/performance.md).
        buildTypes.release.aot {
            mode = AotMode.AppCdsAuto
        }
        // No ProGuard: JNA (libmpv), Room and kotlinx.serialization find classes by reflection, and
        // the size it would save matters less than a release that behaves like the tested build.
        buildTypes.release.proguard {
            isEnabled = false
        }
    }
}

tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(prepareMpv) }

// Development runs can use a scratch data folder: ./gradlew :desktopApp:run -Pjfr.dataDir=/tmp/x
tasks.withType<JavaExec>().configureEach {
    providers.gradleProperty("jfr.dataDir").orNull?.let { systemProperty("jfr.dataDir", it) }
}
