import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The Deck design system: Material-free Compose Multiplatform theme, tokens, components, icons.
// Leaf library — imports nothing app-specific. android, iOS and desktop JVM.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    android {
        namespace = "dev.youdroid.mobideck.designsystem"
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

    sourceSets {
        commonMain.dependencies {
            api(libs.compose.runtime)
            api(libs.compose.foundation)
            api(libs.compose.ui)
            api(libs.compose.ui.tooling.preview)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        androidMain.dependencies {
            implementation(libs.androidx.core.ktx)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
        }
        // Compose UI (semantics) tests run on iOS: no Robolectric on the Android host, no Skiko runtime on desktop.
        iosTest.dependencies {
            implementation(libs.compose.ui.test)
        }
    }
}
