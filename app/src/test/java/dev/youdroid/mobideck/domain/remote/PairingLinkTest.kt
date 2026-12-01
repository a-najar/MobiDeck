package dev.youdroid.mobideck.domain.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Same cases as desktop-companion/src/profiles/pairing-uri.test.ts — keep them in step. */
class PairingLinkTest {

    private val id = "b1d0c0de-0000-4000-8000-000000000001"
    private val ok = "v=1&host=10.0.0.5&port=7710&id=$id&name=My%20Mac&code=123456"

    @Test
    fun `parses the PROTOCOL md example, ignoring unknown params`() {
        assertEquals(
            PairingLink(listOf("10.0.0.5"), 7710, id, "My Mac", "123456"),
            parsePairingLink("mobideck://pair?$ok&future=1"),
        )
    }

    @Test
    fun `parses what the desktop builds (several hosts, encoded name)`() {
        val link = parsePairingLink(
            "mobideck://pair?v=1&host=192.168.1.20&host=studio-mac.local&port=7710&id=$id&name=Ahmad%27s%20Mac%20%26%20Co&code=012345",
        )
        assertEquals(PairingLink(listOf("192.168.1.20", "studio-mac.local"), 7710, id, "Ahmad's Mac & Co", "012345"), link)
        assertEquals(listOf("192.168.1.20", "studio-mac.local"), link!!.endpoints.map { it.host })
        assertEquals(id, link.endpoints.first().serverId)
    }

    @Test
    fun `rejects the whole link when anything is off`() {
        val bad = listOf(
            "mobideck://evil?$ok",
            "https://pair?$ok",
            "mobideck://pair?" + ok.replace("v=1", "v=2"),
            "mobideck://pair?" + ok.replace("host=10.0.0.5", "host=999.0.0.1"),
            "mobideck://pair?" + ok.replace("host=10.0.0.5", "host=a%20b"),
            "mobideck://pair?" + ok.replace("host=10.0.0.5&", ""),
            "mobideck://pair?$ok&host=a&host=b&host=c&host=d",
            "mobideck://pair?" + ok.replace("port=7710", "port=0"),
            "mobideck://pair?" + ok.replace("port=7710", "port=65536"),
            "mobideck://pair?" + ok.replace("port=7710", "port=77a"),
            "mobideck://pair?" + ok.replace(id, "not-a-uuid"),
            "mobideck://pair?" + ok.replace("name=My%20Mac", "name="),
            "mobideck://pair?" + ok.replace("name=My%20Mac", "name=" + "x".repeat(65)),
            "mobideck://pair?" + ok.replace("name=My%20Mac", "name=a%0Ab"),
            "mobideck://pair?" + ok.replace("code=123456", "code=12345"),
            "mobideck://pair?" + ok.replace("code=123456", "code=%EF%BC%91%EF%BC%92%EF%BC%93%EF%BC%94%EF%BC%95%EF%BC%96"),
            "mobideck://pair?$ok&code=654321",
            "mobideck://pair?" + ok.replace("name=My%20Mac", "name=%ZZ"),
        )
        bad.forEach { uri -> assertNull(uri, parsePairingLink(uri)) }
    }

    @Test
    fun `the pairing code never shows up in logs`() {
        val link = parsePairingLink("mobideck://pair?$ok")!!
        assertFalse(link.toString().contains("123456"))
    }
}
