import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// MobiDeck desktop companion — Compose Desktop shell (tray + windows). Built on :shared:designsystem
// (DeckTheme, no Material) and talks to :desktop:server in-process through CompanionApi (no IPC).
// `./gradlew :desktopApp:run` (window + tray), `./gradlew :desktopApp:run --args="--headless start --port 7712"`
// (companion only). Packaging (phase 6): see the "Phase 6 FOUNDATION" block below and docs/desktop-compose-plan.md.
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

// ---- Phase 6 FOUNDATION: release channel (build time) + packaging skeleton ----
// `-Pmobideck.channel=beta|stable` (default beta) picks the app's name, bundle ID and default port;
// the same values live in :desktop:server `ReleaseChannel` (BuildInfoTest checks they agree).
// Bundle ID: the plan's phase-6 text said `dev.youdroid.mobideck.beta`; the build file already used
// `dev.youdroid.mobideck.companion.beta` (and the beta LaunchAgent label derives from it), so that one
// stays: the beta is the stable ID + ".beta". Never build or run the stable channel against the real 7710.
// `-Pmobideck.version=x.y.z` (default 1.0.0; jpackage needs MAJOR > 0).
val releaseChannels = mapOf(
    "beta" to mapOf("appName" to "MobiDeck Beta", "bundleId" to "dev.youdroid.mobideck.companion.beta", "port" to "7711"),
    "stable" to mapOf("appName" to "MobiDeck", "bundleId" to "dev.youdroid.mobideck.companion", "port" to "7710"),
)
val releaseChannelId: String = providers.gradleProperty("mobideck.channel").orElse("beta").get().trim().lowercase()
val releaseChannel: Map<String, String> = releaseChannels[releaseChannelId]
    ?: throw GradleException("mobideck.channel must be one of ${releaseChannels.keys}, was \"$releaseChannelId\"")
val appVersion: String = providers.gradleProperty("mobideck.version").orElse("1.0.0").get().trim()

/** build/generated/build-info/…/build-info.properties: read by BuildInfo.load() at run time. */
val generateBuildInfo = tasks.register("generateBuildInfo") {
    val values = mapOf("channel" to releaseChannelId, "version" to appVersion) + releaseChannel
    val outDir = layout.buildDirectory.dir("generated/build-info")
    inputs.properties(values)
    outputs.dir(outDir)
    doLast {
        val file = outDir.get().file("dev/youdroid/mobideck/desktop/app/build-info.properties").asFile
        file.parentFile.mkdirs()
        file.writeText(values.toSortedMap().entries.joinToString("\n", postfix = "\n") { (k, v) -> "$k=$v" })
    }
}
sourceSets.main { resources.srcDir(generateBuildInfo) }

/**
 * Every packaging output lives under build/packaging (and jpackage's temp files under build/compose):
 * a `.metadata_never_index` in build/ and build/packaging keeps Spotlight and Launchpad from listing
 * the built apps (the user's installed MobiDeck must stay the only one they see).
 */
val packagingDir = layout.buildDirectory.dir("packaging")
val markBuildNoIndex = tasks.register("markBuildNoIndex") {
    val markers = listOf(layout.buildDirectory.file(".metadata_never_index"), packagingDir.map { it.file(".metadata_never_index") })
    outputs.files(markers)
    doLast { markers.forEach { marker -> marker.get().asFile.apply { parentFile.mkdirs(); if (!exists()) writeText("") } } }
}
tasks.matching { task ->
    val n = task.name
    n.startsWith("package") || n.startsWith("create") && (n.contains("Distributable") || n.contains("RuntimeImage")) || n == "runDistributable" || n == "runReleaseDistributable"
}.configureEach { dependsOn(markBuildNoIndex) }

compose.desktop {
    application {
        mainClass = "dev.youdroid.mobideck.desktop.app.MainKt"
        // The JDK jpackage / jlink come from (Android Studio's JBR has no jpackage):
        // `-Pmobideck.jdk=/path/to/jdk/Contents/Home`, else the JDK Gradle runs on.
        providers.gradleProperty("mobideck.jdk").orNull?.let { javaHome = it }
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi)
            outputBaseDir.set(packagingDir)
            // Beta: its own name and bundle ID, so it installs next to the Electron app (which owns
            // "MobiDeck" / dev.youdroid.mobideck.companion) and gets its own Accessibility grant.
            // The stable channel takes the Electron values at the switch-over (docs/switch-over.md).
            packageName = releaseChannel.getValue("appName")
            packageVersion = appVersion
            macOS {
                bundleID = releaseChannel.getValue("bundleId")
                // PACKAGING: dockName, iconFile, infoPlist (LSUIElement, usage strings, Bonjour), minimumSystemVersion.
                // SIGNING-EXTENSION: entitlementsFile / runtimeEntitlementsFile (Compose signing stays off;
                // the app is signed inside-out by scripts/mac/sign-app.sh).
            }
            // PACKAGING: jvmArgs (--enable-native-access=ALL-UNNAMED, -Xmx), modules(...) (jlink), AppCDS.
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

// ---- LOGIN-SWITCH ----
// Stable-channel checks at unit level (never packaged or run here): the tests get the whole channel
// table (not only the channel being built), so `-Pmobideck.channel=stable` is known to flip to port
// 7710, "MobiDeck" and dev.youdroid.mobideck.companion (ReleaseChannelSwitchTest). The login helper
// and its agent plist are embedded after createDistributable by scripts/mac/embed-login-helper.sh
// (packaging pipeline step 2); no Gradle task, no Info.plist key needed.
tasks.test {
    systemProperty(
        "mobideck.releaseChannels",
        releaseChannels.entries.joinToString(";") { (id, values) -> "$id|${values["appName"]}|${values["bundleId"]}|${values["port"]}" },
    )
    systemProperty("mobideck.packagingDir", layout.projectDirectory.dir("packaging/macos").asFile.absolutePath)
}
