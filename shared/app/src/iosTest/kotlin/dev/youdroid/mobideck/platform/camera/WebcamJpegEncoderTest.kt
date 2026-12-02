package dev.youdroid.mobideck.platform.camera

import dev.youdroid.mobideck.domain.remote.CameraDemand
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFRelease
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreVideo.CVPixelBufferCreate
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetBaseAddressOfPlane
import platform.CoreVideo.CVPixelBufferGetBytesPerRow
import platform.CoreVideo.CVPixelBufferGetBytesPerRowOfPlane
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetHeightOfPlane
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferRefVar
import platform.CoreVideo.CVPixelBufferRelease
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr8BiPlanarFullRange
import platform.ImageIO.CGImageSourceCreateImageAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.posix.memset

/**
 * The real encoder on synthetic camera buffers (the simulator has no camera): the JPEG has exactly
 * the [frameSize] of the demand, and the scaled picture fills it to every edge — no row outside the
 * source image (which would come out black), for both the camera's 4:2:0 format and BGRA.
 */
@OptIn(ExperimentalForeignApi::class)
class WebcamJpegEncoderTest {

    private val encoder = WebcamJpegEncoder()
    private val buffers = mutableListOf<CVPixelBufferRef>()

    @AfterTest
    fun tearDown() {
        encoder.close()
        buffers.forEach(::CVPixelBufferRelease)
    }

    private fun demand(width: Int, height: Int) = CameraDemand(want = true, width = width, height = height, fps = 30)

    @Test
    fun `a landscape 1080p camera frame is scaled down to the demand`() {
        val jpeg = assertNotNull(encoder.encode(whiteYuv(1920, 1080), demand(1280, 720)))
        assertEquals(1280 to 720, jpeg.decodedSize())
    }

    @Test
    fun `a portrait frame fits the landscape demand with white to every edge`() {
        // 1080x1920 into 1920x1080: 607x1080, where scaling both axes by width left a dark bottom row.
        val jpeg = assertNotNull(encoder.encode(whiteBgra(1080, 1920), demand(1920, 1080)))
        assertEquals(607 to 1080, jpeg.decodedSize())
        jpeg.assertEdgesWhite()
    }

    @Test
    fun `the camera's 4-2-0 format is converted and fills the frame`() {
        val jpeg = assertNotNull(encoder.encode(whiteYuv(1080, 1920), demand(1920, 1080)))
        assertEquals(607 to 1080, jpeg.decodedSize())
        jpeg.assertEdgesWhite()
    }

    @Test
    fun `a frame smaller than the demand is never scaled up and sizes can change between frames`() {
        assertEquals(640 to 480, assertNotNull(encoder.encode(whiteYuv(640, 480), demand(1920, 1080))).decodedSize())
        assertEquals(480 to 360, assertNotNull(encoder.encode(whiteYuv(640, 480), demand(640, 360))).decodedSize())
    }

    @Test
    fun `a closed encoder encodes nothing`() {
        encoder.close()
        assertNull(encoder.encode(whiteBgra(64, 48), demand(64, 48)))
        encoder.close() // idempotent
    }

    private fun whiteBgra(width: Int, height: Int): CVPixelBufferRef = pixelBuffer(width, height, kCVPixelFormatType_32BGRA) { buffer ->
        memset(CVPixelBufferGetBaseAddress(buffer), WHITE, (CVPixelBufferGetBytesPerRow(buffer) * CVPixelBufferGetHeight(buffer)).convert())
    }

    /** Full-range 4:2:0, the format `AVCaptureVideoDataOutput` delivers by default: Y = 255, Cb = Cr = 128. */
    private fun whiteYuv(width: Int, height: Int): CVPixelBufferRef = pixelBuffer(width, height, kCVPixelFormatType_420YpCbCr8BiPlanarFullRange) { buffer ->
        memset(CVPixelBufferGetBaseAddressOfPlane(buffer, 0u), WHITE, (CVPixelBufferGetBytesPerRowOfPlane(buffer, 0u) * CVPixelBufferGetHeightOfPlane(buffer, 0u)).convert())
        memset(CVPixelBufferGetBaseAddressOfPlane(buffer, 1u), NEUTRAL_CHROMA, (CVPixelBufferGetBytesPerRowOfPlane(buffer, 1u) * CVPixelBufferGetHeightOfPlane(buffer, 1u)).convert())
    }

    private fun pixelBuffer(width: Int, height: Int, format: UInt, fill: (CVPixelBufferRef) -> Unit): CVPixelBufferRef {
        val buffer = memScoped {
            val out = alloc<CVPixelBufferRefVar>()
            assertEquals(0, CVPixelBufferCreate(null, width.convert(), height.convert(), format, null, out.ptr))
            assertNotNull(out.value)
        }
        buffers += buffer
        CVPixelBufferLockBaseAddress(buffer, 0u)
        fill(buffer)
        CVPixelBufferUnlockBaseAddress(buffer, 0u)
        return buffer
    }

    private fun ByteArray.decodedSize(): Pair<Int, Int> = withDecoded { image, _ ->
        CGImageGetWidth(image).toInt() to CGImageGetHeight(image).toInt()
    }

    /** Every pixel of the outermost rows and columns is (near) white. */
    private fun ByteArray.assertEdgesWhite() = withDecoded { image, _ ->
        val width = CGImageGetWidth(image).toInt()
        val height = CGImageGetHeight(image).toInt()
        val rowBytes = width * RGBA
        val pixels = UByteArray(rowBytes * height)
        val space = CGColorSpaceCreateDeviceRGB()
        pixels.usePinned { pinned ->
            val context = CGBitmapContextCreate(
                pinned.addressOf(0), width.convert(), height.convert(), 8u, rowBytes.convert(), space,
                CGImageAlphaInfo.kCGImageAlphaNoneSkipLast.value,
            )
            CGContextDrawImage(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()), image)
            CGContextRelease(context)
        }
        CGColorSpaceRelease(space)
        val edges = (0 until width).flatMap { x -> listOf(x to 0, x to height - 1) } +
            (0 until height).flatMap { y -> listOf(0 to y, width - 1 to y) }
        edges.forEach { (x, y) ->
            val i = y * rowBytes + x * RGBA
            val darkest = minOf(pixels[i], pixels[i + 1], pixels[i + 2]).toInt()
            assertTrue(darkest >= NEAR_WHITE, "pixel ($x, $y) of $width x $height is $darkest, not white")
        }
    }

    private fun <T> ByteArray.withDecoded(block: (platform.CoreGraphics.CGImageRef, Int) -> T): T {
        val data = usePinned { CFDataCreate(null, it.addressOf(0).reinterpret<UByteVar>(), size.convert()) }
        val source = assertNotNull(CGImageSourceCreateWithData(data, null))
        val image = assertNotNull(CGImageSourceCreateImageAtIndex(source, 0u, null))
        try {
            return block(image, size)
        } finally {
            CGImageRelease(image)
            CFRelease(source)
            CFRelease(data)
        }
    }

    private companion object {
        const val WHITE = 0xFF
        const val NEUTRAL_CHROMA = 0x80
        const val RGBA = 4
        const val NEAR_WHITE = 235
    }
}
