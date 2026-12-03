package dev.youdroid.mobideck.desktop.app.packaging

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.w3c.dom.Element

/**
 * The Info.plist fragments (`desktopApp/packaging/macos/info-plist/`, joined in name order into
 * `infoPlist.extraKeysRawXml`): each one is well-formed key / value pairs, no key is set twice, and
 * PACKAGING's keys match what the Electron companion ships (desktop-companion/package.json).
 */
class InfoPlistFragmentsTest {
    private val fragments: List<File> = PackagingFiles.infoPlistDir.listFiles { f -> f.name.endsWith(".xml") }.orEmpty().sortedBy { it.name }

    @Test
    fun `every fragment is key - value pairs and no key appears twice`() {
        assertTrue(fragments.any { it.name == "10-packaging.xml" }, "10-packaging.xml present: ${fragments.map { it.name }}")
        val owners = mutableMapOf<String, String>()
        for (fragment in fragments) {
            for (key in parse(fragment).keys) {
                val previous = owners.put(key, fragment.name)
                assertEquals(null, previous, "$key is set in both $previous and ${fragment.name}")
            }
        }
    }

    @Test
    fun `the joined fragments are one valid dict`() {
        val joined = fragments.joinToString("\n") { it.readText().trim() } // what build.gradle.kts passes
        val entries = parseDict(joined)
        assertEquals(fragments.sumOf { parse(it).size }, entries.size)
    }

    @Test
    fun `menu bar only, usage strings and Bonjour as in the Electron companion`() {
        val keys = parse(File(PackagingFiles.infoPlistDir, "10-packaging.xml"))
        val electron = Json.parseToJsonElement(File(PackagingFiles.root, "desktop-companion/package.json").readText())
            .jsonObject.getValue("build").jsonObject.getValue("mac").jsonObject.getValue("extendInfo").jsonObject

        assertEquals("true", keys.getValue("LSUIElement").tagName)
        assertEquals(electron.getValue("LSUIElement").jsonPrimitive.content, "true")
        for (key in listOf("NSAppleEventsUsageDescription", "NSLocalNetworkUsageDescription")) {
            assertEquals(electron.getValue(key).jsonPrimitive.content, keys.getValue(key).textContent, key)
        }
        val bonjour = keys.getValue("NSBonjourServices")
        assertEquals("array", bonjour.tagName)
        assertEquals(
            electron.getValue("NSBonjourServices").jsonArray.map { it.jsonPrimitive.content },
            bonjour.childElements().map { it.textContent.trim() },
        )
        assertEquals(listOf("_mobideck._tcp"), bonjour.childElements().map { it.textContent.trim() })
        val camera = keys.getValue("NSCameraUsageDescription")
        assertEquals("string", camera.tagName)
        assertTrue(camera.textContent.contains("Camera extension"), camera.textContent)
    }

    private fun parse(fragment: File): Map<String, Element> = parseDict(fragment.readText())

    /** key → value element of `<dict>$xml</dict>`; fails on a key without a value or a stray element. */
    private fun parseDict(xml: String): Map<String, Element> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isNamespaceAware = false
        }
        val dict = factory.newDocumentBuilder().parse("<dict>$xml</dict>".byteInputStream()).documentElement
        val children = dict.childElements()
        assertTrue(children.size % 2 == 0, "odd number of elements: ${children.map { it.tagName }}")
        return children.chunked(2).associate { (key, value) ->
            assertEquals("key", key.tagName, "expected <key>, got <${key.tagName}>")
            assertTrue(value.tagName in VALUE_TAGS, "value of ${key.textContent} is <${value.tagName}>")
            key.textContent.trim() to value
        }
    }

    private fun Element.childElements(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    private companion object {
        val VALUE_TAGS = setOf("string", "true", "false", "integer", "real", "array", "dict", "date", "data")
    }
}
