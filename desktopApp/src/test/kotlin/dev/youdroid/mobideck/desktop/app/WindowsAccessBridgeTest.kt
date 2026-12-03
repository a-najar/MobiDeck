package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Phase 7 review: Windows screen readers get the Java Access Bridge; nothing changes on macOS. */
class WindowsAccessBridgeTest {
    @Test
    fun `Windows with the bridge in the runtime names it, unless someone already chose`() {
        assertEquals(WindowsAccessBridge.PROVIDER, WindowsAccessBridge.propertyValue(Platform.Windows, null, bridgeInRuntime = true))
        assertEquals(WindowsAccessBridge.PROVIDER, WindowsAccessBridge.propertyValue(Platform.Windows, " ", bridgeInRuntime = true))
        assertNull(WindowsAccessBridge.propertyValue(Platform.Windows, "com.example.Other", bridgeInRuntime = true))
        assertNull(WindowsAccessBridge.propertyValue(Platform.Windows, null, bridgeInRuntime = false), "a missing provider would be a fatal AWTError")
        assertNull(WindowsAccessBridge.propertyValue(Platform.Mac, null, bridgeInRuntime = true))
    }

    @Test
    fun `enable leaves macOS alone`() {
        val before = System.getProperty(WindowsAccessBridge.PROPERTY)
        WindowsAccessBridge.enable(Platform.Mac)
        assertEquals(before, System.getProperty(WindowsAccessBridge.PROPERTY))
    }

    @Test
    fun `the packaged runtime keeps jdk_accessibility (the bridge)`() {
        val build = File("build.gradle.kts").readText()
        val modules = Regex("""^\s*modules\(([^)]*)\)""", RegexOption.MULTILINE).find(build)?.groupValues?.get(1).orEmpty()
        assertTrue("\"${WindowsAccessBridge.MODULE}\"" in modules, modules)
    }
}
