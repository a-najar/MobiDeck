// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.detekt) apply false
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

// Guardrails: module dependency rules (checkModuleDependencies). See CONTRIBUTING.md.
apply(from = "gradle/module-rules.gradle.kts")

// Guardrails: lint. detekt (code smells + the ktlint formatting rules through its wrapper + Compose rules)
// on every module's Kotlin sources, one task per module: `./gradlew detekt`. Existing findings are in
// config/detekt/baseline/<module>.xml; new code must not add any. Config: config/detekt/detekt.yml.
subprojects {
    if (!file("src").isDirectory) return@subprojects
    apply(plugin = "dev.detekt")
    val baselineName = path.removePrefix(":").replace(':', '-')
    extensions.configure<dev.detekt.gradle.extensions.DetektExtension> {
        buildUponDefaultConfig.set(true)
        parallel.set(true)
        config.setFrom(rootProject.file("config/detekt/detekt.yml"))
        baseline.set(rootProject.file("config/detekt/baseline/$baselineName.xml"))
        source.setFrom(fileTree("src") { include("**/*.kt", "**/*.kts"); exclude("**/build/**") }, file("build.gradle.kts"))
    }
    dependencies {
        "detektPlugins"(rootProject.libs.detekt.ktlint.wrapper)
        "detektPlugins"(rootProject.libs.compose.rules.detekt)
    }
}

// One entry point per CI job of .github/workflows/checks.yml (names are stable: they are required checks).
tasks.register("architectureCheck") {
    group = "verification"
    description = "Module dependency rules + Konsist import/layer rules (fast: no app compilation)."
    dependsOn("checkModuleDependencies", ":architecture:test")
}
