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

// Development runs can use a scratch data folder: ./gradlew :desktopApp:run -Pjfr.dataDir=/tmp/x
tasks.withType<JavaExec>().configureEach {
    providers.gradleProperty("jfr.dataDir").orNull?.let { systemProperty("jfr.dataDir", it) }
}
