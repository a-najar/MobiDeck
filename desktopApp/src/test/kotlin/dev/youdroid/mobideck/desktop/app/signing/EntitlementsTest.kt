package dev.youdroid.mobideck.desktop.app.signing

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.w3c.dom.Element

/**
 * Phase 6 SIGNING-EXTENSION: the entitlement files scripts/mac/sign-app.sh applies
 * (desktopApp/packaging/macos). The JVM needs JIT under the hardened runtime; an ad-hoc file must
 * never carry a restricted (com.apple.developer.*) entitlement, or AMFI kills the app at launch.
 */
class EntitlementsTest {
    private val dir = File("packaging/macos")

    /** The `<key>`s whose value is `<true/>` (all ours are booleans). */
    private fun trueKeys(name: String): Set<String> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        val dict = factory.newDocumentBuilder().parse(File(dir, name)).getElementsByTagName("dict").item(0) as Element
        val children = (0 until dict.childNodes.length).map { dict.childNodes.item(it) }.filterIsInstance<Element>()
        return children.zipWithNext().filter { (k, v) -> k.tagName == "key" && v.tagName == "true" }.map { it.first.textContent }.toSet()
    }

    private val jvm = setOf(
        "com.apple.security.cs.allow-jit",
        "com.apple.security.cs.allow-unsigned-executable-memory",
        "com.apple.security.cs.disable-library-validation",
        "com.apple.security.automation.apple-events",
        "com.apple.security.network.server",
        "com.apple.security.network.client",
    )

    @Test
    fun `the Developer ID and ad-hoc files grant the JVM the same keys`() {
        assertEquals(jvm, trueKeys("entitlements.plist"))
        assertEquals(jvm, trueKeys("entitlements.adhoc.plist"))
    }

    @Test
    fun `restricted entitlements live only in the helper's file`() {
        assertTrue(trueKeys("entitlements.plist").none { it.startsWith("com.apple.developer.") })
        assertTrue(trueKeys("entitlements.adhoc.plist").none { it.startsWith("com.apple.developer.") })
        assertEquals(setOf("com.apple.developer.system-extension.install"), trueKeys("entitlements.sysext-helper.plist"))
    }

    @Test
    fun `the Info plist fragment is a key and a string`() {
        val xml = File(dir, "info-plist/20-camera-extension.xml").readText()
        assertTrue("<key>NSSystemExtensionUsageDescription</key>" in xml)
        assertTrue(Regex("<string>[^<]+</string>").containsMatchIn(xml))
    }
}
