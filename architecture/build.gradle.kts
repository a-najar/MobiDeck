import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Architecture tests (Konsist): import and layer rules over the Kotlin sources of every module.
// They parse sources from disk and link against no project module, so they run without compiling
// the app: `./gradlew :architecture:test`. The rules and their allow-list are in src/test.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
    testImplementation(libs.konsist)
}

tasks.test {
    // The sources are the input, not the classpath: always rerun when asked.
    inputs.files(
        fileTree(rootDir) {
            include("**/src/**/*.kt")
            exclude("**/build/**", "**/node_modules/**", "architecture/**")
        },
    ).withPropertyName("checkedSources").withPathSensitivity(PathSensitivity.RELATIVE)
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
