package dev.youdroid.mobideck.desktop.server.discovery

import kotlin.test.Test
import kotlin.test.assertEquals

class MdnsAnswersTest {
    private fun name(vararg labels: String): ByteArray =
        labels.flatMap { listOf(it.toByteArray().size.toByte()) + it.toByteArray().toList() }.toByteArray() + byteArrayOf(0)

    private fun response(records: List<ByteArray>, question: ByteArray = ByteArray(0), questionCount: Int = 0): ByteArray =
        byteArrayOf(0, 0, 0x84.toByte(), 0, 0, questionCount.toByte(), 0, records.size.toByte(), 0, 0, 0, 0) +
            question + records.fold(ByteArray(0)) { all, record -> all + record }

    private fun ptr(owner: ByteArray, target: ByteArray, ttl: Int = 4500): ByteArray =
        owner + byteArrayOf(0, 12, 0, 1, (ttl shr 24).toByte(), (ttl shr 16).toByte(), (ttl shr 8).toByte(), ttl.toByte(), 0, target.size.toByte()) + target

    @Test
    fun `reads instance names from PTR answers, following compression and skipping goodbyes`() {
        val service = name("_mobideck", "_tcp", "local")
        // The question puts the service name at offset 12, so later names can point at it.
        val question = service + byteArrayOf(0, 12, 0, 1)
        val pointer = byteArrayOf(0xc0.toByte(), 12)
        val packet = response(
            listOf(
                ptr(pointer, byteArrayOf(10) + "Studio Mac".toByteArray() + pointer),
                ptr(service, name("Office PC", "_mobideck", "_tcp", "local")),
                ptr(service, name("Gone", "_mobideck", "_tcp", "local"), ttl = 0),
                ptr(name("_other", "_tcp", "local"), name("Printer", "_other", "_tcp", "local")),
            ),
            question = question,
            questionCount = 1,
        )
        assertEquals(setOf("Studio Mac", "Office PC"), MdnsAnswers.instanceNames(packet, DiscoveryRules.SERVICE_TYPE))
    }

    @Test
    fun `ignores queries, truncated packets and compression loops`() {
        assertEquals(emptySet(), MdnsAnswers.instanceNames(MdnsQuery.ptrQuery(DiscoveryRules.SERVICE_TYPE), DiscoveryRules.SERVICE_TYPE))
        assertEquals(emptySet(), MdnsAnswers.instanceNames(byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 1), DiscoveryRules.SERVICE_TYPE))
        val loop = byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 0, 0xc0.toByte(), 12)
        assertEquals(emptySet(), MdnsAnswers.instanceNames(loop, DiscoveryRules.SERVICE_TYPE))
    }
}
