import java.util.Properties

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
        // The release workflow (.github/workflows/mobideck-release.yml) passes these from the tag;
        // local builds keep 1 / "1.0".
        versionCode = providers.gradleProperty("mobideck.versionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("mobideck.versionName").orNull ?: "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Release signing: keystore/keystore.properties locally (git-ignored), or the MOBIDECK_KEYSTORE_*
    // environment variables in CI (.github/workflows/mobideck-release.yml). Without either, release
    // builds are unsigned. See docs/android-signing.md.
    val keystoreProps = Properties().apply {
        val local = rootProject.file("keystore/keystore.properties")
        if (local.isFile) local.inputStream().use { load(it) }
    }
    fun signingValue(prop: String, env: String): String? =
        providers.environmentVariable(env).orNull ?: keystoreProps.getProperty(prop)
    val storePath = signingValue("storeFile", "MOBIDECK_KEYSTORE_FILE")
    signingConfigs {
        if (storePath != null) {
            create("release") {
                storeFile = rootProject.file("keystore").resolve(storePath).takeIf { it.isFile } ?: file(storePath)
                storePassword = signingValue("storePassword", "MOBIDECK_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "MOBIDECK_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "MOBIDECK_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            optimization {
                enable = true
                // No io.ktor: :shared:core's Ktor transport lives in ktorMain (iOS + desktop only).
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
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
