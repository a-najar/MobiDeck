package dev.youdroid.mobideck.desktop.app.packaging.windows

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Phase 7 FOUNDATION: the MSI upgrade codes in desktopApp/build.gradle.kts (handed over as a system property). */
class WindowsMsiSkeletonTest {
    private val uuids: Map<String, String> by lazy {
        val raw = assertNotNull(System.getProperty("mobideck.windowsUpgradeUuids"), "run through Gradle (the phase 7 block passes the table)")
        raw.split(';').associate { entry -> entry.substringBefore('|') to entry.substringAfter('|') }
    }

    @Test
    fun `every channel has its own valid upgrade code, fixed forever`() {
        assertEquals(ReleaseChannel.entries.map { it.id }.toSet(), uuids.keys)
        uuids.values.forEach { UUID.fromString(it) }
        assertEquals(uuids.size, uuids.values.map { it.uppercase() }.toSet().size, "beta and stable must install side by side")
        // Changing one strands every installed copy (the next MSI installs next to it instead of upgrading).
        assertEquals("86BAD44A-4003-48AD-880F-080050A5C3F8", uuids["beta"])
        assertEquals("A912B185-25AB-4DA8-ACB2-7160D3DBC38F", uuids["stable"])
    }
}
