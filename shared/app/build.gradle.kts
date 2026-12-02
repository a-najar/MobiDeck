import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// MobiDeck app layer: screens, ViewModels, DI container, platform services. android + iOS.
// iOS consumes it as the static framework "MobiDeckShared" (see iosMain MainViewController).
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    android {
        // Same package as the old :app R class, so screens keep `import dev.youdroid.mobideck.R`.
        // (:androidApp uses the namespace dev.youdroid.mobideck.android; applicationId is unchanged.)
        namespace = "dev.youdroid.mobideck"
        compileSdk = 37
        minSdk = 24
        withHostTest {
            isIncludeAndroidResources = true
        }
        androidResources { enable = true }
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
    }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "MobiDeckShared"
            isStatic = true
        }
    }

    compilerOptions {
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
        optIn.add("kotlin.concurrent.atomics.ExperimentalAtomicApi")
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":shared:core"))
            api(project(":shared:designsystem"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.jetbrains.lifecycle.viewmodel)
            implementation(libs.jetbrains.lifecycle.viewmodel.compose)
            implementation(libs.jetbrains.lifecycle.runtime.compose)
            implementation(libs.jetbrains.navigationevent.compose)
            implementation(libs.compose.components.resources)
        }
        commonTest {
            // Shared fakes from :shared:core (KMP has no testFixtures); see docs/kmp-architecture.md.
            kotlin.srcDir("../core/src/testFixtures/kotlin")
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
        androidMain.dependencies {
            implementation(libs.androidx.core.ktx)
            implementation(libs.androidx.activity.compose)
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.okhttp)
            // v1.5 Webcam mode: the phone's camera as the Mac's webcam.
            implementation(libs.androidx.camera.core)
            implementation(libs.androidx.camera.camera2)
            implementation(libs.androidx.camera.lifecycle)
            implementation(libs.androidx.camera.view)
            // In-app QR scan of the desktop's pairing code: phone camera apps don't open mobideck:// links.
            // Pure Java, Apache-2.0, no Google Play services.
            implementation(libs.zxing.core)
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin) // IosAppContainer's socket engine
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
        }
        // Compose UI (semantics) tests run on iOS: the Android host has no Robolectric.
        iosTest.dependencies {
            implementation(libs.compose.ui.test)
        }
    }
}

// Strings / plurals for the common screens (src/commonMain/composeResources). The Android `R` strings
// that remain in androidMain/res are only those the :androidApp shell reads (app name, relay notification).
compose.resources {
    packageOfResClass = "dev.youdroid.mobideck.resources"
    publicResClass = false
}
