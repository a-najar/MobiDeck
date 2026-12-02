package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import kotlin.test.Test
import kotlin.test.assertEquals

class DiscoveredDesktopsTest {

    @Test
    fun `txt name and id win over the service name`() {
        assertEquals(
            DesktopEndpoint("10.0.0.2", 7710, "Studio Mac", serverId = "srv-1"),
            discoveredEndpoint("mobideck-abc", "10.0.0.2", 7710, mapOf("name" to "Studio Mac", "id" to "srv-1")),
        )
    }

    @Test
    fun `missing or blank txt values fall back`() {
        assertEquals(
            DesktopEndpoint("10.0.0.2", 7710, "mobideck-abc", serverId = null),
            discoveredEndpoint("mobideck-abc", "10.0.0.2", 7710, mapOf("name" to " ", "id" to "")),
        )
    }

    @Test
    fun `the list is alphabetical ignoring case and follows removals`() {
        val desktops = DiscoveredDesktops()
        desktops.put("b", DesktopEndpoint("10.0.0.2", 1, "beta"))
        desktops.put("a", DesktopEndpoint("10.0.0.1", 1, "Alpha"))
        desktops.put("c", DesktopEndpoint("10.0.0.3", 1, "Gamma"))
        desktops.put("b", DesktopEndpoint("10.0.0.9", 1, "beta")) // re-resolved: replaced, not added
        desktops.remove("c")

        assertEquals(listOf("Alpha" to "10.0.0.1", "beta" to "10.0.0.9"), desktops.snapshot().map { it.name to it.host })
    }
}
