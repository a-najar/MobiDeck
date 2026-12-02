package dev.youdroid.mobideck.platform.deeplink

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeepLinkInboxTest {
    private val link = "mobideck://pair?v=1&host=192.168.1.20&port=7710&code=123456"

    @Test
    fun `holds a mobideck link until consumed`() {
        val inbox = DeepLinkInbox()
        assertTrue(inbox.deliver(link))
        assertEquals(link, inbox.pending.value)
        inbox.consume(link)
        assertNull(inbox.pending.value)
    }

    @Test
    fun `rejects other schemes and blank input`() {
        val inbox = DeepLinkInbox()
        assertFalse(inbox.deliver("https://example.com/?code=123456"))
        assertFalse(inbox.deliver("   "))
        assertNull(inbox.pending.value)
    }

    @Test
    fun `trims whitespace and accepts any scheme case`() {
        val inbox = DeepLinkInbox()
        assertTrue(inbox.deliver("  MobiDeck://pair?code=1 \n"))
        assertEquals("MobiDeck://pair?code=1", inbox.pending.value)
    }

    @Test
    fun `a newer link replaces an unread one and survives consuming the older`() {
        val inbox = DeepLinkInbox()
        inbox.deliver("mobideck://pair?code=1")
        inbox.deliver("mobideck://pair?code=2")
        inbox.consume("mobideck://pair?code=1")
        assertEquals("mobideck://pair?code=2", inbox.pending.value)
    }
}
