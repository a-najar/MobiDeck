import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// MobiDeck desktop companion — Compose Desktop shell (tray + windows). Built on :shared:designsystem
// (DeckTheme, no Material) and talks to :desktop:server in-process through CompanionApi (no IPC).
// `./gradlew :desktopApp:run`. Packaging (jpackage DMG/MSI, signing) is phase 6.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":desktop:server"))
    implementation(project(":shared:designsystem"))
    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.swing) // Dispatchers.Main on the AWT event thread

    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(testFixtures(project(":desktop:server")))
}

compose.desktop {
    application {
        mainClass = "dev.youdroid.mobideck.desktop.app.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi)
            // Beta: its own name and bundle ID, so it installs next to the Electron app (which owns
            // "MobiDeck" / dev.youdroid.mobideck.companion) and gets its own Accessibility grant.
            // Switch to the Electron values when the Electron companion is retired (phase 6).
            packageName = "MobiDeck Beta"
            packageVersion = "1.0.0"
            macOS { bundleID = "dev.youdroid.mobideck.companion.beta" }
        }
    }
}

// Dev runs must never touch the user's real ~/.mobideck (same rule as :desktop:server).
tasks.withType<JavaExec>().configureEach {
    if (name == "run" && providers.environmentVariable("MOBIDECK_HOME").orNull == null) {
        environment("MOBIDECK_HOME", layout.buildDirectory.dir("dev-home").get().asFile.absolutePath)
    }
}

tasks.test {
    useJUnit()
    environment("MOBIDECK_HOME", layout.buildDirectory.dir("test-home").get().asFile.absolutePath)
    // Headless screenshots (screens/ScreensRenderTest): build/screens/<name>.png, no Screen Recording needed.
    systemProperty("mobideck.screens", layout.buildDirectory.dir("screens").get().asFile.absolutePath)
    systemProperty("java.awt.headless", "true")
}
