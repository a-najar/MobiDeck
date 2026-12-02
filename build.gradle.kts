// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.multiplatform) apply false
}

// MobiDeck ships its own design system (DeckTheme). Material must never reach any classpath on any
// target, not even transitively — this makes an accidental `import androidx.compose.material3.*`
// a compile error everywhere (Android, iOS, desktop). NoMaterialTest backs it up with readable output.
// F14: several simulators share a name on the dev Mac. SIMULATOR_UDID pins the Kotlin/Native
// simulator tests (`:shared:*:iosSimulatorArm64Test`) to one device; unset, Kotlin's default is used.
val simulatorUdid: String? = providers.environmentVariable("SIMULATOR_UDID").orNull
subprojects {
    if (simulatorUdid != null) {
        tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
            device.set(simulatorUdid)
        }
    }
    configurations.configureEach {
        exclude(group = "androidx.compose.material")
        exclude(group = "androidx.compose.material3")
        exclude(group = "org.jetbrains.compose.material")
        exclude(group = "org.jetbrains.compose.material3")
    }
}
