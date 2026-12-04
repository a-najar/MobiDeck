package dev.youdroid.mobideck.architecture

/**
 * The import rules, from `.claude/skills/clean-architecture`, `docs/kmp-architecture.md` and
 * `docs/desktop-compose-plan.md`. Each rule maps a set of files to the imports they must not have.
 */
object Rules {
    const val NO_MATERIAL = "no-material"
    const val COMMON_PLATFORM_FREE = "common-platform-free"
    const val PROTOCOL_LEAF = "protocol-leaf"
    const val DESIGNSYSTEM_LEAF = "designsystem-leaf"
    const val DOMAIN_PURE = "domain-pure"
    const val DOMAIN_NO_PROTOCOL = "domain-no-protocol"
    const val DATA_NO_UI = "data-no-ui"
    const val UI_NO_DATA = "ui-no-data"
    const val PHONE_VM_NO_PLATFORM = "phone-viewmodel-no-platform"
    const val DESKTOP_VM_NO_UI = "desktop-viewmodel-no-ui"
    const val SERVER_HEADLESS = "server-headless"
    const val DESKTOP_APP_NOT_PHONE = "desktop-app-not-phone"

    private const val BASE = "dev.youdroid.mobideck"

    /** Compose Material in any form. The Deck design system replaces it. */
    val MATERIAL = listOf(
        "androidx.compose.material",
        "androidx.compose.material3",
        "org.jetbrains.compose.material",
        "org.jetbrains.compose.material3",
    )

    /**
     * `androidx.*` packages that are published as JetBrains **multiplatform** artifacts (Compose Multiplatform,
     * multiplatform lifecycle and navigationevent): they compile for Android, iOS and desktop, so common code
     * may use them. Every other `androidx.*` package is Android-only.
     */
    val MULTIPLATFORM_ANDROIDX = listOf(
        "androidx.compose.runtime",
        "androidx.compose.foundation",
        "androidx.compose.ui",
        "androidx.compose.animation",
        "androidx.lifecycle",
        "androidx.navigationevent",
        "androidx.annotation",
        "androidx.collection",
    )

    /** Platform APIs that must never reach common code (they don't exist on every target). */
    val PLATFORM_APIS = listOf("android", "java", "javax", "okhttp3", "platform", "kotlinx.cinterop")

    /** Phone app layers that live in :shared:app. */
    val PHONE_APP_LAYERS = listOf("$BASE.ui", "$BASE.di", "$BASE.platform")

    /** UI toolkits a headless module must not use. */
    val UI_TOOLKITS = listOf("androidx.compose", "org.jetbrains.compose", "org.jetbrains.skia", "org.jetbrains.skiko", "javax.swing", "java.awt.event")

    fun allViolations(files: List<SourceFile>): List<Violation> = buildList {
        for (file in files) {
            for (import in file.imports) {
                check(file, import)?.let(::addAll)
            }
        }
    }

    private fun check(file: SourceFile, import: String): List<Violation>? {
        val found = mutableListOf<Violation>()
        fun flag(rule: String) = found.add(Violation(rule, file.path, import))
        val pkg = file.packageName

        // 1. No Material, anywhere (production and tests, every module).
        if (import.isUnderAny(MATERIAL)) flag(NO_MATERIAL)

        // 2. Common source sets compile for Android, iOS and desktop: no platform APIs, and androidx only
        //    where it is a multiplatform artifact.
        if (file.sourceSet == "commonMain" || file.sourceSet == "commonTest") {
            val androidOnly = import.isUnder("androidx") && !import.isUnderAny(MULTIPLATFORM_ANDROIDX)
            if (import.isUnderAny(PLATFORM_APIS) || androidOnly) flag(COMMON_PLATFORM_FREE)
        }

        if (file.isProduction) {
            // 3. The wire protocol is shared by every side: it imports no other MobiDeck code and no platform.
            if (file.module == "shared/protocol") {
                val otherMobiDeck = import.isUnder(BASE) && !import.isUnder("$BASE.protocol")
                if (otherMobiDeck || import.isUnder("androidx") || import.isUnder("io.ktor") || import.isUnder("okio")) {
                    flag(PROTOCOL_LEAF)
                }
            }
            // 4. The design system is a leaf: nothing app-specific (ui, domain, data, protocol, desktop, …).
            if (file.module == "shared/designsystem" || pkg.startsWith("$BASE.designsystem")) {
                if (import.isUnder(BASE) && !import.isUnder("$BASE.designsystem")) flag(DESIGNSYSTEM_LEAF)
            }
            // 5. Domain: plain Kotlin. No data, ui, di, platform ports, design system, Compose, lifecycle,
            //    platform APIs or transport libraries.
            if (file.inPackage("$BASE.domain")) {
                val forbidden = listOf("$BASE.data", "$BASE.designsystem", "androidx", "org.jetbrains.compose", "io.ktor", "okio") +
                    PHONE_APP_LAYERS + PLATFORM_APIS
                if (import.isUnderAny(forbidden)) flag(DOMAIN_PURE)
                // Wire types are mapped to the domain in data (RemoteProtocolMapping); the domain doesn't see them.
                if (import.isUnder("$BASE.protocol")) flag(DOMAIN_NO_PROTOCOL)
            }
            // 6. Data implements domain ports: it never reaches up into ui / di / design system / Compose.
            if (file.inPackage("$BASE.data")) {
                val forbidden = PHONE_APP_LAYERS + listOf("$BASE.designsystem", "androidx.compose", "androidx.lifecycle", "org.jetbrains.compose")
                if (import.isUnderAny(forbidden)) flag(DATA_NO_UI)
            }
            // 7. Phone UI goes through the domain; only di/ wires data implementations.
            if (file.inPackage("$BASE.ui")) {
                if (import.isUnder("$BASE.data") || import.isUnderAny(listOf("io.ktor", "okhttp3", "okio"))) flag(UI_NO_DATA)
            }
            // 8. Phone view models: state holders over domain ports. No platform APIs, no Compose UI, no design
            //    system, no data implementations (androidx.compose.runtime for @Immutable/@Stable is fine).
            if (file.module == "shared/app" && file.classNames.any { it.endsWith("ViewModel") }) {
                val forbidden = PLATFORM_APIS + listOf(
                    "androidx.compose.ui", "androidx.compose.foundation", "androidx.compose.animation",
                    "androidx.activity", "androidx.core", "$BASE.designsystem", "$BASE.data",
                )
                if (import.isUnderAny(forbidden)) flag(PHONE_VM_NO_PLATFORM)
            }
            // 9. Desktop view models: no Compose UI, Swing / AWT or design system (they are tested headless).
            if (file.module == "desktopApp" && file.classNames.any { it.endsWith("ViewModel") }) {
                val forbidden = listOf(
                    "androidx.compose.ui", "androidx.compose.foundation", "androidx.compose.animation",
                    "org.jetbrains.skia", "javax.swing", "java.awt", "$BASE.designsystem",
                )
                if (import.isUnderAny(forbidden)) flag(DESKTOP_VM_NO_UI)
            }
            // 10. The desktop server is headless: no UI toolkit, no desktop app, no phone app code.
            if (file.module == "desktop/server") {
                val forbidden = UI_TOOLKITS + PHONE_APP_LAYERS + listOf(
                    "$BASE.desktop.app", "$BASE.designsystem", "$BASE.domain", "$BASE.data",
                )
                if (import.isUnderAny(forbidden)) flag(SERVER_HEADLESS)
            }
            // 11. The desktop app is not the phone app: no phone ui / di / platform code.
            if (file.module == "desktopApp" && import.isUnderAny(PHONE_APP_LAYERS)) flag(DESKTOP_APP_NOT_PHONE)
        }
        return found.ifEmpty { null }
    }
}
