import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import javax.inject.Inject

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

// ---- PACKAGING (phase 6, plan item 1) ----
// The packaged app: JVM options, minimal jlink runtime, Info.plist, icon, AppCDS. `scripts/package-mac.sh`
// runs the pipeline (createDistributable + appCdsArchive → embed → sign → check → DMG) and
// `scripts/check-mac-bundle.sh` checks a bundle. Numbers: docs/desktop-compose-plan.md ("PACKAGING measurements").
val macPackaging = layout.projectDirectory.dir("packaging/macos")

/**
 * Info.plist keys from fragments, one file per phase-6 agent (10-packaging, 20-camera-extension,
 * 30-login): the `.xml` files in `packaging/macos/info-plist` joined in name order. Read at configuration time
 * (the configuration cache tracks the files).
 */
val infoPlistFragments: String = macPackaging.dir("info-plist").asFile
    .listFiles { file -> file.isFile && file.name.endsWith(".xml") }.orEmpty()
    .sortedBy { it.name }
    .joinToString("\n") { it.readText().trim() }

/**
 * The packaged app's JVM options (the launcher's .cfg; `run` gets them too):
 * - D20: JNA (OSHI, the input helper bindings) calls restricted methods; without the flag every start
 *   warns (JDK 17 accepts it, 22+ needs it).
 * - D26: a 64 MiB relay clipboard transfer is held in the heap while it runs (plus a copy when it is
 *   handed to the clipboard), next to the webcam window's frames, the clipboard history previews and
 *   Compose itself. 768 MiB leaves room for that and caps the default (a quarter of the Mac's RAM)
 *   for a menu-bar app.
 */
val packagedJvmArgs = listOf("--enable-native-access=ALL-UNNAMED", "-Xmx768m")

compose.desktop {
    application {
        jvmArgs += packagedJvmArgs
        nativeDistributions {
            // jlink: the plugin's defaults (java.base, java.desktop, java.logging, jdk.crypto.ec) plus what
            // `./gradlew :desktopApp:suggestRuntimeModules` (jdeps) finds: java.instrument (coroutines debug
            // probes), java.management (OSHI, coroutines), java.net.http (artwork downloads; HTTPS with the
            // java.base cacerts + jdk.crypto.ec), jdk.unsupported (sun.misc.Unsafe: JNA, Ktor, Skiko).
            // jdk.accessibility: the Java Access Bridge, how NVDA / JAWS read the window on Windows
            // (WindowsAccessBridge.kt turns it on; phase 7 review). Not jdk.localedata (the UI is English).
            modules("java.instrument", "java.management", "java.net.http", "jdk.unsupported", "jdk.accessibility")
            vendor = "MobiDeck"
            copyright = "Apache-2.0"
            description = "MobiDeck desktop companion"
            macOS {
                // Referenced, never copied: the Electron app's icon.
                iconFile.set(rootProject.layout.projectDirectory.file("desktop-companion/assets/icon.icns"))
                dockName = releaseChannel.getValue("appName")
                appCategory = "public.app-category.utilities"
                // The Camera Extension (mac-camera) targets 13.0; SMAppService (login item) is 13+.
                minimumSystemVersion = "13.0"
                infoPlist { extraKeysRawXml = infoPlistFragments }
            }
        }
    }
}

// D20 in the test JVMs too (`run` has it from jvmArgs above).
tasks.test { jvmArgs("--enable-native-access=ALL-UNNAMED") }

/**
 * AppCDS for the packaged app. JDK 17's jlink'd runtime has no `bin/java` and no default CDS archive
 * (so a dynamic archive has no base): this writes a static archive of the JDK + app classes the
 * companion loads at start.
 * 1. Training: the bundle's own launcher, `--headless start --no-os` (every OS edge off: no mDNS, no osascript readers) on an ephemeral port with a temp
 *    MOBIDECK_HOME (seeded with `packaging/macos/appcds/training-profile.json`: the example deck's first
 *    page, no openApp icons to fetch) and ephemeral camera / webcam ports, with `-XX:DumpLoadedClassList` (through
 *    JAVA_TOOL_OPTIONS, which the jpackage launcher's JVM reads); SIGTERM once it listens.
 * 2. Dump: the launcher with `-Xshare:dump -XX:SharedClassListFile -XX:SharedArchiveFile` (the run-time
 *    classpath; the JVM exits after writing the archive).
 * 3. Proof: `-Xshare:on` (fails if the archive can't be mapped) + `--headless help`.
 * 4. The .cfg gets `-Xshare:auto -XX:SharedArchiveFile=$APPDIR/mobideck.jsa`: a stale archive is
 *    skipped, never fatal; JDK 15+ maps it wherever the app is copied (the classpath is relative).
 * The window's Compose classes are not in it (a build never opens the window). Runs after
 * createDistributable and before embedding / signing (scripts/package-mac.sh).
 */
abstract class AppCdsArchiveTask : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations
    @get:Internal abstract val appDir: DirectoryProperty
    @get:Internal abstract val appName: Property<String>
    @get:Internal abstract val archiveName: Property<String>
    @get:Internal abstract val workDir: DirectoryProperty
    @get:Internal abstract val trainingProfile: RegularFileProperty

    @TaskAction
    fun run() {
        val app = appDir.get().asFile.resolve("${appName.get()}.app")
        val launcher = app.resolve("Contents/MacOS/${appName.get()}")
        val cfg = app.resolve("Contents/app/${appName.get()}.cfg")
        val archive = app.resolve("Contents/app/${archiveName.get()}")
        if (!launcher.canExecute() || !cfg.isFile) throw GradleException("appCdsArchive: no app image at $app (run createDistributable first)")
        val work = workDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        val classList = work.resolve("classes.lst")
        // Idempotent: an earlier archive and its .cfg lines go first (the training run must not use them).
        writeLines(cfg, cfg.readLines().filterNot { "-XX:SharedArchiveFile=" in it || "-Xshare:" in it })
        archive.delete()

        train(launcher, work, classList)
        if (!classList.isFile || classList.length() == 0L) throw GradleException("appCdsArchive: the training run wrote no class list")

        // JAVA_TOOL_OPTIONS splits on spaces ("MobiDeck Beta.app"): the archive is written in the work dir, then copied.
        val built = work.resolve(archive.name)
        val dump = launch(launcher, work, "dump", "-Xshare:dump -XX:SharedClassListFile=${classList.absolutePath} -XX:SharedArchiveFile=${built.absolutePath}")
        if (dump != 0 || !built.isFile) throw GradleException("appCdsArchive: -Xshare:dump failed ($dump), see ${work.resolve("dump.log")}")
        val proof = launch(launcher, work, "proof", "-Xshare:on -XX:SharedArchiveFile=${built.absolutePath}", "--headless", "help")
        if (proof != 0) throw GradleException("appCdsArchive: the archive does not map with -Xshare:on ($proof), see ${work.resolve("proof.log")}")
        built.copyTo(archive, overwrite = true)

        val lines = cfg.readLines().toMutableList()
        val javaOptions = lines.indexOf("[JavaOptions]")
        if (javaOptions < 0) throw GradleException("appCdsArchive: no [JavaOptions] in $cfg")
        lines.addAll(javaOptions + 1, listOf("java-options=-Xshare:auto", "java-options=-XX:SharedArchiveFile=\$APPDIR/${archiveName.get()}"))
        writeLines(cfg, lines)
        val classes = classList.readLines().count { it.isNotBlank() && !it.startsWith("#") }
        logger.lifecycle("appCdsArchive: ${archive.length() / (1024 * 1024)} MB, $classes classes → $archive")
    }

    private fun writeLines(file: File, lines: List<String>) = file.writeText(lines.joinToString("\n", postfix = "\n"))

    private fun launch(launcher: File, work: File, step: String, javaToolOptions: String, vararg args: String): Int {
        val log = work.resolve("$step.log")
        return log.outputStream().use { out ->
            exec.exec {
                commandLine(listOf(launcher.absolutePath) + args)
                environment("JAVA_TOOL_OPTIONS", javaToolOptions)
                environment("MOBIDECK_HOME", work.resolve("home-$step").absolutePath)
                standardOutput = out
                errorOutput = out
                isIgnoreExitValue = true
            }.exitValue
        }
    }

    /** The headless companion until it listens (OS edges off: --no-os, temp home, ephemeral ports). */
    private fun train(launcher: File, work: File, classList: File) {
        val ports = List(3) { ServerSocket(0).use { socket -> socket.localPort } }
        val log = work.resolve("training.log")
        // A deck without openApp keys: their icons would be fetched with osascript (NSWorkspace) at start.
        val home = work.resolve("home-training").apply { mkdirs() }
        trainingProfile.get().asFile.copyTo(home.resolve("profile.json"))
        val builder = ProcessBuilder(launcher.absolutePath, "--headless", "start", "--port", ports[0].toString(), "--no-os")
            .redirectErrorStream(true)
            .redirectOutput(log)
        builder.environment().apply {
            put("JAVA_TOOL_OPTIONS", "-XX:DumpLoadedClassList=${classList.absolutePath}")
            put("MOBIDECK_HOME", home.absolutePath)
            put("MOBIDECK_CAMERA_PORT", ports[1].toString())
            put("MOBIDECK_WEBCAM_HTTP_PORT", ports[2].toString())
            remove("MOBIDECK_PORT")
        }
        val process = builder.start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while ("listening" !in log.readText()) {
                if (!process.isAlive) throw GradleException("appCdsArchive: the training run exited (${process.exitValue()}), see $log")
                if (System.nanoTime() > deadline) throw GradleException("appCdsArchive: the training run did not listen within 60 s, see $log")
                Thread.sleep(100)
            }
            Thread.sleep(1_500) // the first pairing code, the mDNS registration, the status flows
        } finally {
            process.destroy() // SIGTERM: the shutdown hook stops the companion
            if (!process.waitFor(20, TimeUnit.SECONDS)) process.destroyForcibly().waitFor()
        }
    }
}

tasks.register<AppCdsArchiveTask>("appCdsArchive") {
    group = "compose desktop"
    description = "Adds an AppCDS archive to the app image (after createDistributable, before embedding and signing)."
    dependsOn("createDistributable")
    appDir.set(packagingDir.map { it.dir("main/app") })
    appName.set(releaseChannel.getValue("appName"))
    archiveName.set("mobideck.jsa")
    workDir.set(layout.buildDirectory.dir("tmp/appcds"))
    trainingProfile.set(macPackaging.file("appcds/training-profile.json"))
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

// ---- Phase 7 FOUNDATION: Windows MSI skeleton (beta channel first) ----
// `./gradlew :desktopApp:packageMsi -Pmobideck.channel=beta` on Windows (jpackage + WiX 3 on PATH);
// configures on macOS, runs only on Windows. Per-user install: %LOCALAPPDATA%\<appName>, no admin
// rights, no UAC at install. The upgrade code is fixed per channel FOREVER: it is how an MSI finds the
// earlier version to replace (a new UUID = two installs side by side), and beta and stable differ so
// they install next to each other. Values are passed to the tests (WindowsMsiSkeletonTest).
// WIN-PACKAGING appends its own block below: iconFile (desktop-companion/assets/icon.ico, referenced),
// shortcut / menu, dirChooser, AppCDS (only if it pays off), the firewall and login item wiring.
val windowsUpgradeUuids = mapOf(
    "beta" to "86BAD44A-4003-48AD-880F-080050A5C3F8",
    "stable" to "A912B185-25AB-4DA8-ACB2-7160D3DBC38F",
)

compose.desktop {
    application {
        nativeDistributions {
            windows {
                upgradeUuid = windowsUpgradeUuids.getValue(releaseChannelId)
                perUserInstall = true
                // Start menu folder; the app's own entry is named after the channel (packageName).
                menuGroup = "MobiDeck"
                // MSI ProductVersion: MAJOR.MINOR.BUILD, each < 256 / 256 / 65536 (1.0.0 by default).
                msiPackageVersion = appVersion
            }
        }
    }
}

tasks.test {
    systemProperty("mobideck.windowsUpgradeUuids", windowsUpgradeUuids.entries.joinToString(";") { (id, uuid) -> "$id|$uuid" })
    systemProperty("mobideck.windowsChannel", releaseChannelId)
}
// ---- Phase 7 FOUNDATION end ----

// ---- WIN-PACKAGING (phase 7, plan items 1, 3 and 4) ----
// The rest of the MSI: icon, Start menu and desktop shortcuts, no install-folder chooser (per-user under
// %LOCALAPPDATA%\<appName>, from the FOUNDATION block), and a GUI launcher (no console window). The JVM
// options are the shared `packagedJvmArgs` (D20, D26) and the jlink module list is shared too.
// `scripts/package-windows.ps1` runs the pipeline on Windows (createDistributable → sign the launcher →
// packageMsi from that app image → sign the MSI); `scripts/sign-windows.ps1` signs (certificate from
// the environment only). The launcher is `build/packaging/main/app/<Name>/<Name>.exe`, the MSI
// `build/packaging/main/msi/<Name>-<version>.msi`.
// No AppCDS on Windows (yet): the macOS archive buys ~13 % of a warm start for 30 MB, and a Windows
// variant needs its own training run on Windows, which cannot be measured here; revisit with numbers
// from the Windows CI job (docs/desktop-compose-plan.md, WIN-PACKAGING notes).
val windowsIcon = rootProject.layout.projectDirectory.file("desktop-companion/assets/icon.ico")

compose.desktop {
    application {
        nativeDistributions {
            windows {
                // Referenced, never copied: the Electron app's icon (launcher, shortcuts, Apps & features).
                iconFile.set(windowsIcon)
                // Start menu (folder "MobiDeck") and a desktop shortcut, as the Electron app's NSIS installer.
                menu = true
                shortcut = true
                // Per-user install: nothing to choose (the folder is %LOCALAPPDATA%\<appName>).
                dirChooser = false
                // A tray app: no console window behind it (the CI smoke test polls the port instead).
                console = false
            }
        }
    }
}

tasks.test {
    val windows = compose.desktop.application.nativeDistributions.windows
    systemProperty(
        "mobideck.windowsPackaging",
        listOf(
            "iconFile" to windows.iconFile.get().asFile.absolutePath,
            "menu" to windows.menu,
            "shortcut" to windows.shortcut,
            "dirChooser" to windows.dirChooser,
            "console" to windows.console,
            "perUserInstall" to windows.perUserInstall,
            "menuGroup" to windows.menuGroup,
            "packageName" to releaseChannel.getValue("appName"),
            "jvmArgs" to packagedJvmArgs.joinToString(" "),
        ).joinToString(";") { (key, value) -> "$key=$value" },
    )
}
// ---- WIN-PACKAGING end ----
