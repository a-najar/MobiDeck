import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// MobiDeck core: domain (pure models, ports, rules) + data (protocol mapping, transports, relay).
// The wire codec itself lives in :shared:protocol.
// commonMain must stay free of platform APIs: it is shared by the Android app, the iOS app and a
// future Compose Desktop companion (the `desktop` JVM target).
// ktorMain / ktorTest sit between common and the iOS + desktop targets only: the common Ktor
// transport (KtorDeckSocketFactory) never reaches Android, which ships OkHttpDeckSocketFactory.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    android {
        namespace = "dev.youdroid.mobideck.core"
        compileSdk = 37
        minSdk = 24
        withHostTest {}
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
    }
    iosArm64()
    iosSimulatorArm64()
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
    }

    @OptIn(ExperimentalKotlinGradlePluginApi::class)
    applyDefaultHierarchyTemplate {
        common {
            group("ktor") {
                group("ios")
                withJvm() // the desktop target
            }
        }
    }

    compilerOptions {
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
        optIn.add("kotlin.concurrent.atomics.ExperimentalAtomicApi")
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        commonMain.dependencies {
            // The wire protocol (message types, codec, pairing link), shared with the desktop server.
            api(project(":shared:protocol"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.atomicfu)
            implementation(libs.kotlinx.serialization.json)
            api(libs.okio)
        }
        getByName("ktorMain").dependencies {
            api(libs.ktor.client.core) // KtorDeckSocketFactory / deckHttpClient take Ktor types
            implementation(libs.ktor.client.websockets)
        }
        commonTest {
            // Shared fakes (also compiled into :shared:app tests); see docs/kmp-architecture.md.
            kotlin.srcDir("src/testFixtures/kotlin")
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
                implementation(libs.okio.fakefilesystem)
                // Test-only: ClipboardSnippetKeysTest checks icon names against DeckSymbols.
                // Production core code never depends on the design system.
                implementation(project(":shared:designsystem"))
            }
        }
        androidMain.dependencies {
            implementation(libs.androidx.core.ktx)
            // Android ships OkHttpDeckSocketFactory and no Ktor at all (see ktorMain).
            implementation(libs.okhttp)
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        getByName("desktopMain").dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        getByName("androidHostTest") {
            // The MockWebServer suites also run on KtorDeckSocketFactory over Ktor's OkHttp engine
            // (the code path iOS takes above its engine). ktorMain is compiled into these host tests
            // only, never into the Android library.
            kotlin.srcDir("src/ktorMain/kotlin")
            // ...and so do the Ktor-only suites (backpressure), so testAndroidHostTest alone covers them.
            kotlin.srcDir("src/ktorTest/kotlin")
            dependencies {
                implementation(libs.junit)
                implementation(libs.okhttp)
                implementation(libs.okhttp.mockwebserver)
                implementation(libs.ktor.client.core)
                implementation(libs.ktor.client.websockets)
                implementation(libs.ktor.client.okhttp)
            }
        }
    }
}
