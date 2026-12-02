package dev.youdroid.mobideck.platform.camera

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrDecoderTest {
    private val link = "mobideck://pair?v=1&host=192.168.1.20&port=7710&id=00000000-0000-4000-8000-000000000000&name=My%20Mac&code=123456"

    /** A QR code drawn the way the camera sees it: dark modules on a white page, with a margin. */
    private fun frame(text: String, size: Int = 400, rowStride: Int = size): ByteArray {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        return ByteArray(rowStride * size) { i ->
            val x = i % rowStride
            val y = i / rowStride
            if (x < size && matrix[x, y]) 0 else 0xF0.toByte()
        }
    }

    @Test fun `reads the pairing link from a frame`() =
        assertEquals(link, QrDecoder().decode(frame(link), 400, 400))

    @Test fun `honours a row stride wider than the image`() =
        assertEquals(link, QrDecoder().decode(frame(link, rowStride = 448), 400, 400, rowStride = 448))

    @Test fun `a frame without a code gives null`() =
        assertNull(QrDecoder().decode(ByteArray(320 * 240) { 0x80.toByte() }, 320, 240))

    @Test fun `a buffer too small for the size gives null instead of crashing`() =
        assertNull(QrDecoder().decode(ByteArray(10), 320, 240))
}
