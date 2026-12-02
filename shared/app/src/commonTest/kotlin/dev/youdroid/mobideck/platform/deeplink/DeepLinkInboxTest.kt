package dev.youdroid.mobideck.platform.deeplink

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DeepLinkInboxTest {
    private val link = "mobideck://pair?v=1&host=192.168.1.20&port=7710&code=123456"

    @Test
    fun `holds a mobideck link until taken`() {
        val inbox = DeepLinkInbox()
        assertTrue(inbox.deliver(link))
        assertEquals(link, inbox.pending)
        assertEquals(link, inbox.take())
        assertNull(inbox.pending)
        assertNull(inbox.take())
    }

    @Test
    fun `rejects other schemes and blank input`() {
        val inbox = DeepLinkInbox()
        assertFalse(inbox.deliver("https://example.com/?code=123456"))
        assertFalse(inbox.deliver("   "))
        assertNull(inbox.pending)
    }

    @Test
    fun `trims whitespace and accepts any scheme case`() {
        val inbox = DeepLinkInbox()
        assertTrue(inbox.deliver("  MobiDeck://pair?code=1 \n"))
        assertEquals("MobiDeck://pair?code=1", inbox.pending)
    }

    @Test
    fun `a newer link replaces an unread one`() {
        val inbox = DeepLinkInbox()
        inbox.deliver("mobideck://pair?code=1")
        inbox.deliver("mobideck://pair?code=2")
        assertEquals("mobideck://pair?code=2", inbox.take())
    }

    @Test
    fun `cold launch - a link delivered before the receiver starts is replayed once`() = runTest {
        val inbox = DeepLinkInbox()
        inbox.deliver(link)
        val received = mutableListOf<String>()

        val receiver = launch { inbox.receiveEach(received::add) }
        runCurrent()

        assertEquals(listOf(link), received)
        assertNull(inbox.pending)
        receiver.cancel()
    }

    @Test
    fun `warm - a link delivered while the receiver runs is handed over once`() = runTest {
        val inbox = DeepLinkInbox()
        val received = mutableListOf<String>()
        val receiver = launch { inbox.receiveEach(received::add) }
        runCurrent()

        inbox.deliver(link)
        runCurrent()

        assertEquals(listOf(link), received)
        receiver.cancel()
    }

    @Test
    fun `a receiver that restarts does not get an already handled link again`() = runTest {
        val inbox = DeepLinkInbox()
        inbox.deliver(link)
        val received = mutableListOf<String>()
        val first = launch { inbox.receiveEach(received::add) }
        runCurrent()
        first.cancel()

        val again = launch { inbox.receiveEach(received::add) }
        runCurrent()

        assertEquals(listOf(link), received)
        again.cancel()
    }

    @Test
    fun `two receivers - each link reaches exactly one`() = runTest {
        val inbox = DeepLinkInbox()
        val received = mutableListOf<String>()
        val first = launch { inbox.receiveEach(received::add) }
        val second = launch { inbox.receiveEach(received::add) }
        runCurrent()

        inbox.deliver(link)
        runCurrent()

        assertEquals(listOf(link), received)
        first.cancel()
        second.cancel()
    }

    @Test
    fun `the same link opened again after it was handled is delivered again`() = runTest {
        val inbox = DeepLinkInbox()
        val received = mutableListOf<String>()
        val receiver = launch { inbox.receiveEach(received::add) }
        runCurrent()

        inbox.deliver(link)
        runCurrent()
        inbox.deliver(link)
        runCurrent()

        assertEquals(listOf(link, link), received)
        receiver.cancel()
    }
}
