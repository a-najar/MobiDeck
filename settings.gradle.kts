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
// Kotlin Multiplatform: the wire protocol (messages both ways, codec, pairing link). android, iOS, desktop JVM.
include(":shared:protocol")
// Kotlin Multiplatform: domain + data (protocol mapping, networking). android, iOS, desktop JVM.
include(":shared:core")
// Kotlin Multiplatform: the Material-free Deck design system. android, iOS, desktop JVM.
include(":shared:designsystem")
// Kotlin Multiplatform: screens, ViewModels, DI. android + iOS (framework "MobiDeckShared").
include(":shared:app")
// Desktop companion (replaces the Electron app in desktop-companion/; see docs/desktop-compose-plan.md).
// Kotlin/JVM: headless server — Ktor WebSockets, pairing, storage in ~/.mobideck, discovery, actions.
include(":desktop:server")
// Compose Desktop application: tray + windows, talks to :desktop:server in-process.
include(":desktopApp")
// Konsist architecture tests (layer and import rules over every module's sources). See CONTRIBUTING.md.
include(":architecture")
