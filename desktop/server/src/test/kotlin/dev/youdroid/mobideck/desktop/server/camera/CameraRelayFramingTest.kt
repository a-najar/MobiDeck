package dev.youdroid.mobideck.desktop.server.camera

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** relay-framing.test.ts ported, plus the golden vectors shared with Node (relay-framing-fixtures.test.ts). */
class CameraRelayFramingTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun json(text: String) = text.encodeToByteArray()

    @Test
    fun encodesTypeLengthPayload() {
        assertContentEquals(bytes(0x01, 0, 0, 0, 3, 0xff, 0xd8, 0xff), CameraRelayFraming.encode(CameraRelayFrameType.JPEG, bytes(0xff, 0xd8, 0xff)))
        val control = CameraRelayFraming.hello()
        assertEquals(0x02, control[0].toInt())
        assertEquals(control.size - 5, ((control[3].toInt() and 0xff) shl 8) or (control[4].toInt() and 0xff))
        assertEquals("""{"hello":"mobideck","v":1}""", control.copyOfRange(5, control.size).decodeToString())
        assertEquals("""{"source":null}""", CameraRelayFraming.source(null).copyOfRange(5, 20).decodeToString())
    }

    @Test
    fun decodesFramesSplitAcrossChunksAndSeveralInOneChunk() {
        val stream = CameraRelayFraming.encode(CameraRelayFrameType.DEMAND, json("""{"want":true}""")) + CameraRelayFraming.encode(0x7f, ByteArray(0))
        val decoder = CameraRelayDecoder()
        val out = (stream.indices step 3).flatMap { decoder.push(stream, it, minOf(3, stream.size - it)) }
        assertEquals(listOf(0x10 to """{"want":true}""", 0x7f to ""), out.map { it.type to it.payload.decodeToString() })
        assertEquals(2, CameraRelayDecoder().push(stream).size)
    }

    @Test
    fun rejectsAHeaderAnnouncingMoreThan2MiBBeforeThePayloadArrives() {
        val header = CameraRelayFraming.header(0x10, 0)
        val tooBig = CameraRelayFraming.MAX_PAYLOAD_BYTES + 1
        header[1] = (tooBig ushr 24).toByte(); header[2] = (tooBig ushr 16).toByte(); header[3] = (tooBig ushr 8).toByte(); header[4] = tooBig.toByte()
        assertFailsWith<CameraRelayFramingException> { CameraRelayDecoder().push(header) }
        assertFailsWith<CameraRelayFramingException> { CameraRelayFraming.header(0x01, CameraRelayFraming.MAX_PAYLOAD_BYTES + 1) }
        CameraRelayFraming.header(0x01, CameraRelayFraming.MAX_PAYLOAD_BYTES)
        assertFailsWith<CameraRelayFramingException> { CameraRelayDecoder().push(bytes(0x10, 0xff, 0xff, 0xff, 0xff)) }
    }

    @Test
    fun aLargePayloadDoesNotKeepTheBufferLargeOnceItIsRead() {
        val decoder = CameraRelayDecoder()
        val initial = decoder.capacity
        val big = CameraRelayFraming.encode(0x7F, ByteArray(CameraRelayFraming.MAX_PAYLOAD_BYTES - 10) { 1 })
        // Split, so the decoder has to grow to hold the payload.
        assertTrue(decoder.push(big, 0, big.size / 2).isEmpty())
        assertTrue(decoder.capacity > initial)
        assertEquals(1, decoder.push(big, big.size / 2, big.size - big.size / 2).size)
        assertEquals(initial, decoder.capacity, "back to the initial buffer once nothing is pending")
        // Still decodes normally afterwards.
        val small = CameraRelayFraming.encode(0x7F, byteArrayOf(1, 2, 3))
        assertContentEquals(byteArrayOf(1, 2, 3), decoder.push(small).single().payload)
    }

    @Test
    fun parsesDemandClampingSizesAndFallingBackToTheDefaults() {
        val none = CameraDemand.NONE
        assertEquals(CameraDemand(true, 1920, 1080, 24), CameraRelayFraming.parseDemand(json("""{"want":true,"width":1920,"height":1080,"fps":24}"""), none))
        assertEquals(CameraDemand(true, 1280, 720, 30), CameraRelayFraming.parseDemand(json("""{"want":true}"""), none))
        assertEquals(CameraDemand(false, 7680, 16, 30), CameraRelayFraming.parseDemand(json("""{"want":false,"width":99999,"height":1,"fps":120}"""), none))
        assertEquals(CameraDemand(true, 1280, 720, 30), CameraRelayFraming.parseDemand(json("""{"want":true,"width":"big","fps":29.6}"""), none))
        assertNull(CameraRelayFraming.parseDemand(json("""{"width":1280}"""), none))
        assertNull(CameraRelayFraming.parseDemand(json("[true]"), none))
        assertNull(CameraRelayFraming.parseDemand(json("not json"), none))
    }

    @Test
    fun decoderKeepsWorkingAcrossManyLargeFrames() {
        val payload = ByteArray(300_000) { (it * 31).toByte() }
        val frame = CameraRelayFraming.encode(CameraRelayFrameType.JPEG, payload)
        val decoder = CameraRelayDecoder()
        var seen = 0
        repeat(20) { round ->
            var at = 0
            while (at < frame.size) {
                val n = minOf(frame.size - at, 4096 + round * 17)
                decoder.push(frame, at, n).forEach { assertContentEquals(payload, it.payload); seen++ }
                at += n
            }
        }
        assertEquals(20, seen)
    }

    // ---- golden vectors (protocol/fixtures/camera-relay) ----

    private val vectors: List<Pair<String, JsonObject>> by lazy {
        val dir: Path = Paths.get(System.getProperty("mobideck.fixtures") ?: "../../protocol/fixtures").resolve("camera-relay")
        Files.list(dir).use { files ->
            files.filter { it.name.endsWith(".json") }.sorted().toList().map { it.name to Json.parseToJsonElement(it.readText()).jsonObject }
        }
    }

    private fun hex(text: String): ByteArray = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun decode(bytes: ByteArray, step: Int): List<CameraRelayFrame> {
        val decoder = CameraRelayDecoder()
        if (step == 0) return decoder.push(bytes)
        return (bytes.indices step step).flatMap { decoder.push(bytes, it, minOf(step, bytes.size - it)) }
    }

    @Test
    fun goldenVectorsDecodeAndEncodeByteForByte() {
        assertTrue(vectors.size >= 10, "camera-relay vectors missing")
        for ((name, vector) in vectors) {
            val frame = hex(vector.getValue("frame").jsonPrimitive.content)
            if ("error" in vector) {
                assertFailsWith<CameraRelayFramingException>(name) { CameraRelayDecoder().push(frame) }
                continue
            }
            if ("incomplete" in vector) {
                assertEquals(emptyList(), CameraRelayDecoder().push(frame), name)
                continue
            }
            val expected = vector["decoded"]?.jsonArray?.map {
                CameraRelayFrame(it.jsonObject.getValue("type").jsonPrimitive.int, hex(it.jsonObject.getValue("payload").jsonPrimitive.content))
            }
            for (step in listOf(0, 1, 3)) {
                val frames = decode(frame, step)
                if (expected != null) assertEquals(expected, frames, "$name step $step") else assertEquals(1, frames.size, "$name step $step")
            }
            val first = if (expected == null) decode(frame, 0).single() else null
            if (expected != null) {
                assertContentEquals(frame, expected.fold(ByteArray(0)) { acc, f -> acc + CameraRelayFraming.encode(f.type, f.payload) }, name)
            }
            vector["control"]?.jsonObject?.let { control ->
                assertContentEquals(frame, CameraRelayFraming.encodeControl(control), name)
                assertEquals(CameraRelayFrameType.CONTROL, first!!.type)
                assertEquals(control, Json.parseToJsonElement(first.payload.decodeToString()))
            }
            vector["demand"]?.let { demand ->
                assertEquals(CameraRelayFrameType.DEMAND, first!!.type, name)
                val parsed = CameraRelayFraming.parseDemand(first.payload, CameraDemand.NONE)
                if (demand is JsonNull) {
                    assertNull(parsed, name)
                } else {
                    val o = demand.jsonObject
                    assertEquals(CameraDemand(o.getValue("want").jsonPrimitive.boolean, o.getValue("width").jsonPrimitive.int, o.getValue("height").jsonPrimitive.int, o.getValue("fps").jsonPrimitive.int), parsed, name)
                }
            }
        }
    }

    @Test
    fun helloAndSourceMatchTheGoldenControlFrames() {
        val byName = vectors.toMap()
        assertContentEquals(hex(byName.getValue("control-hello.json").getValue("frame").jsonPrimitive.content), CameraRelayFraming.hello())
        assertContentEquals(hex(byName.getValue("control-source-null.json").getValue("frame").jsonPrimitive.content), CameraRelayFraming.source(null))
        assertContentEquals(hex(byName.getValue("control-source.json").getValue("frame").jsonPrimitive.content), CameraRelayFraming.source("Pixel 9"))
    }
}
