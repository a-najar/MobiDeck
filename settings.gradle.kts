pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "MobiDeck"

// Thin Android application shell (Activity, Application, manifest, foreground service).
include(":androidApp")
// Kotlin Multiplatform: domain + data (protocol, networking). android, iOS, desktop JVM.
include(":shared:core")
// Kotlin Multiplatform: the Material-free Deck design system. android, iOS, desktop JVM.
include(":shared:designsystem")
// Kotlin Multiplatform: screens, ViewModels, DI. android + iOS (framework "MobiDeckShared").
include(":shared:app")
