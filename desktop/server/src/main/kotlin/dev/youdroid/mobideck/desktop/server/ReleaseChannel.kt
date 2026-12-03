package dev.youdroid.mobideck.desktop.server

/**
 * Which app a build is (phase 6). Picked at build time by the Gradle property `mobideck.channel`
 * (`beta` by default) and baked into the packaged app (`:desktopApp` BuildInfo); the Gradle build
 * keeps its own copy of these values for jpackage, and a `:desktopApp` test checks the two agree.
 *
 * - [Beta] runs next to the shipping Electron app: its own name, bundle ID (so its own
 *   Accessibility grant and login item) and the dev port 7711.
 * - [Stable] is the switch-over: it takes the Electron app's name, bundle ID and PROTOCOL.md's port 7710.
 *
 * Both use the same data folder (`~/.mobideck`) as the Electron app; that is what makes the switch
 * a no-op for the user's decks and paired phones.
 */
enum class ReleaseChannel(
    /** The Gradle property value and the `build-info.properties` value. */
    val id: String,
    /** The app's name (bundle name, menu bar, System Settings lists). */
    val appName: String,
    /** CFBundleIdentifier. */
    val bundleId: String,
    /** The port the packaged app listens on unless `MOBIDECK_PORT` / `--port` says otherwise. */
    val defaultPort: Int,
) {
    Beta("beta", "MobiDeck Beta", "dev.youdroid.mobideck.companion.beta", ServerConfig.DEV_PORT),
    Stable("stable", "MobiDeck", "dev.youdroid.mobideck.companion", ServerConfig.PROTOCOL_PORT),
    ;

    /**
     * The label of the login agent bundled in the app (`Contents/Library/LaunchAgents/<label>.plist`,
     * registered with `SMAppService.agent`); distinct per channel.
     */
    val loginItemLabel: String get() = "$bundleId.login"

    /**
     * The label of the per-user fallback LaunchAgent (`~/Library/LaunchAgents/<label>.plist`). Not
     * [loginItemLabel]: launchd loads that file at every login, and a job already loaded under the
     * bundled agent's label would make `SMAppService.register()` fail (review finding, phase 6).
     */
    val fallbackLoginItemLabel: String get() = "$bundleId.login.fallback"

    companion object {
        val DEFAULT = Beta

        /** Pure: `"beta"` / `"stable"` (case-insensitive, trimmed); null for anything else. */
        fun fromId(id: String?): ReleaseChannel? = entries.firstOrNull { it.id == id?.trim()?.lowercase() }
    }
}
