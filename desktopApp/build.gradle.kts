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

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Jellyfin Rust"
            packageVersion = providers.gradleProperty("app.version").get()
            // From `./gradlew :desktopApp:suggestRuntimeModules` (re-run it when dependencies change),
            // plus jdk.crypto.ec, which TLS to servers with elliptic-curve certificates needs on JDK 21.
            modules("java.instrument", "jdk.unsupported", "jdk.crypto.ec")
            linux {
                // Debian package names must be lowercase without spaces.
                packageName = "jellyfin-rust"
            }
        }
    }
}

// Development runs can use a scratch data folder: ./gradlew :desktopApp:run -Pjfr.dataDir=/tmp/x
tasks.withType<JavaExec>().configureEach {
    providers.gradleProperty("jfr.dataDir").orNull?.let { systemProperty("jfr.dataDir", it) }
}
