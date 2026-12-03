import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// MobiDeck desktop companion — headless server (Kotlin/JVM). Ports the Electron companion's core
// (desktop-companion/src) behind ports: Ktor WebSocket server, sessions, pairing, ~/.mobideck
// storage, mDNS discovery, actions, remote input. See docs/desktop-compose-plan.md.
//
// `./gradlew :desktop:server:run --args="start --port 7711"` runs it headless. Unless MOBIDECK_HOME
// is set, `run` uses build/dev-home, never the real ~/.mobideck.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    `java-test-fixtures`
    application
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        optIn.add("kotlinx.serialization.ExperimentalSerializationApi")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

application {
    mainClass.set("dev.youdroid.mobideck.desktop.server.MainKt")
    applicationName = "mobideck-server"
}

dependencies {
    api(project(":shared:protocol"))
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okio) // sha256 for token hashes, like :shared:core
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.websockets)
    implementation(libs.jmdns)
    implementation(libs.oshi.core) // KEYSTATE-LIVE: battery / CPU / memory for live keys
    runtimeOnly(libs.slf4j.simple)

    // In-memory fakes of every port (used by this module's tests and by :desktopApp's tests).
    testFixturesApi(libs.kotlinx.coroutines.core)
    testFixturesApi(libs.kotlinx.serialization.json)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.okhttp)
    testImplementation(libs.ktor.client.websockets)
    // End-to-end: the phone's own client (WebSocketDeckRemote over KtorDeckSocketFactory) against this server.
    testImplementation(project(":shared:core"))
}

// Dev and test runs must never touch the user's real ~/.mobideck.
tasks.named<JavaExec>("run") {
    val devHome = layout.buildDirectory.dir("dev-home").get().asFile
    if (providers.environmentVariable("MOBIDECK_HOME").orNull == null) environment("MOBIDECK_HOME", devHome.absolutePath)
}

tasks.test {
    useJUnit()
    val testHome = layout.buildDirectory.dir("test-home").get().asFile
    environment("MOBIDECK_HOME", testHome.absolutePath)
    // SERVER-CORE: the validator is checked against the golden client→server fixtures.
    systemProperty("mobideck.fixtures", rootProject.file("protocol/fixtures").absolutePath)
    // Phase 4: no test may reach the real (AWT) clipboard or open a window.
    systemProperty("java.awt.headless", "true")
}

// SERVER-CORE: first-run profile.json is the Electron companion's example, bundled at build time
// (never hand-copied, so the two builds create the same deck).
tasks.named<ProcessResources>("processResources") {
    from(rootProject.file("desktop-companion/examples/profile.example.json")) {
        into("dev/youdroid/mobideck/desktop/server/deck")
    }
}

// Dev-only end-to-end harness (src/test/.../dev/E2eHarness.kt): a dry-run companion whose frontmost
// app and deck edits are driven from stdin. Needs MOBIDECK_HOME (a temp folder); never port 7710.
tasks.register<JavaExec>("e2eHarness") {
    group = "verification"
    description = "Dry-run companion driven from stdin, for phone end-to-end checks."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.youdroid.mobideck.desktop.server.dev.E2eHarnessKt")
    standardInput = System.`in`
    systemProperty("java.awt.headless", "true")
}

// CAMERA-IO: the MJPEG stream's "no video" placeholder is the Electron companion's asset, bundled at
// build time (never hand-copied).
tasks.named<ProcessResources>("processResources") {
    from(rootProject.file("desktop-companion/assets/webcam-placeholder.jpg")) {
        into("dev/youdroid/mobideck/desktop/server/camera")
    }
}
