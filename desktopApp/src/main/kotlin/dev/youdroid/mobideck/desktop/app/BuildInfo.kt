package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import java.util.Properties

/**
 * What this build is (phase 6): the release channel and version baked in at build time by
 * `desktopApp/build.gradle.kts` (`generateBuildInfo` → `build-info.properties`, from the Gradle
 * properties `mobideck.channel` and `mobideck.version`). Never read from the environment, so a
 * packaged beta can't be talked into being the stable app.
 */
data class BuildInfo(val channel: ReleaseChannel, val version: String) {
    companion object {
        const val RESOURCE = "/dev/youdroid/mobideck/desktop/app/build-info.properties"

        /** Tests and a classpath without the generated file: the beta channel, version "dev". */
        val DEV = BuildInfo(ReleaseChannel.DEFAULT, "dev")

        /** The generated resource; [DEV] if it is missing or unreadable. */
        fun load(): BuildInfo = BuildInfo::class.java.getResourceAsStream(RESOURCE)
            ?.use { stream -> Properties().apply { load(stream) } }
            ?.let(::parse)
            ?: DEV

        /** Pure: `channel` (unknown → beta) and `version` (blank → "dev"). */
        fun parse(properties: Properties): BuildInfo = BuildInfo(
            channel = ReleaseChannel.fromId(properties.getProperty("channel")) ?: ReleaseChannel.DEFAULT,
            version = properties.getProperty("version")?.trim()?.takeIf { it.isNotEmpty() } ?: DEV.version,
        )
    }
}
