package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.actions.Platform

/**
 * Phase 7 review: on Windows, screen readers that speak Java (NVDA, JAWS) see the Compose window
 * through the Java Access Bridge, which is the `jdk.accessibility` module of the bundled runtime
 * (build.gradle.kts `modules(…)`). The bridge stays off unless `jabswitch /enable` was run for that
 * runtime, which no user of an app-private runtime would do, so the app names it as its assistive
 * technology before AWT starts. Narrator does not speak the Access Bridge. macOS needs nothing
 * (VoiceOver reads AWT's own accessibility).
 */
object WindowsAccessBridge {
    const val PROPERTY = "javax.accessibility.assistive_technologies"

    /** The provider name `jabswitch /enable` writes (`AccessibilityProvider.getName` of the bridge). */
    const val PROVIDER = "com.sun.java.accessibility.AccessBridge"

    const val MODULE = "jdk.accessibility"

    /**
     * The value to set, or null to leave the property alone: only on Windows, only when nobody set
     * one, and only when the runtime has the bridge (a missing provider is a fatal AWTError). Pure.
     */
    fun propertyValue(platform: Platform, current: String?, bridgeInRuntime: Boolean): String? =
        PROVIDER.takeIf { platform == Platform.Windows && current.isNullOrBlank() && bridgeInRuntime }

    /** Before the first AWT / Compose call. */
    fun enable(platform: Platform) {
        if (platform != Platform.Windows) return
        val inRuntime = ModuleLayer.boot().findModule(MODULE).isPresent
        propertyValue(platform, System.getProperty(PROPERTY), inRuntime)?.let { System.setProperty(PROPERTY, it) }
    }
}
