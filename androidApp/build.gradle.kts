// Thin Android shell: MainActivity, MobiDeckApplication, manifest, launcher resources, the relay
// foreground service and the deep-link entry. Screens, ViewModels and DI live in :shared:app.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    // Distinct from :shared:app's namespace (dev.youdroid.mobideck, which owns the R class the
    // screens use). The installed app identity is applicationId, which is unchanged.
    namespace = "dev.youdroid.mobideck.android"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "dev.youdroid.mobideck"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                // io.ktor: :shared:core's common Ktor transport is for iOS/desktop; Android never reaches it.
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**", "io.ktor.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

// Material exclusion for every configuration lives in the root build.gradle.kts (all subprojects).

dependencies {
    implementation(project(":shared:app"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.jetbrains.lifecycle.runtime.compose)
    implementation(libs.jetbrains.lifecycle.viewmodel.compose)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.compose.ui.tooling)
}
