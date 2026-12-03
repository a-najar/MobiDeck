package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class BuildInfoTest {
    private fun props(vararg pairs: Pair<String, String>) = Properties().apply { pairs.forEach { (k, v) -> setProperty(k, v) } }

    @Test
    fun `parses channel and version, defaults to beta and dev`() {
        assertEquals(BuildInfo(ReleaseChannel.Stable, "1.2.3"), BuildInfo.parse(props("channel" to "stable", "version" to "1.2.3")))
        assertEquals(BuildInfo.DEV, BuildInfo.parse(props()))
        assertEquals(BuildInfo(ReleaseChannel.Beta, "dev"), BuildInfo.parse(props("channel" to "prod", "version" to " ")))
    }

    /** The Gradle build keeps its own copy of the channel values (jpackage needs them): they must agree. */
    @Test
    fun `the generated build info matches ReleaseChannel`() {
        val text = assertNotNull(BuildInfo::class.java.getResourceAsStream(BuildInfo.RESOURCE), "generateBuildInfo output on the classpath")
        val generated = text.use { Properties().apply { load(it) } }
        val channel = assertNotNull(ReleaseChannel.fromId(generated.getProperty("channel")))
        assertEquals(channel.appName, generated.getProperty("appName"))
        assertEquals(channel.bundleId, generated.getProperty("bundleId"))
        assertEquals(channel.defaultPort.toString(), generated.getProperty("port"))
        assertEquals(BuildInfo.parse(generated), BuildInfo.load())
    }
}
