package dev.youdroid.mobideck.platform.camera

import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.FrameSize
import dev.youdroid.mobideck.domain.remote.WebcamRules
import dev.youdroid.mobideck.domain.remote.frameSize
import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataCreateMutable
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFNumberDoubleType
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGImageRefVar
import platform.CoreGraphics.CGImageRelease
import platform.CoreMedia.CMSampleBufferGetImageBuffer
import platform.CoreMedia.CMSampleBufferRef
import platform.CoreVideo.CVPixelBufferCreate
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferRefVar
import platform.CoreVideo.CVPixelBufferRelease
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.CoreVideo.kCVReturnSuccess
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithData
import platform.ImageIO.CGImageDestinationFinalize
import platform.ImageIO.kCGImageDestinationLossyCompressionQuality
import platform.VideoToolbox.VTCreateCGImageFromCVPixelBuffer
import platform.VideoToolbox.VTPixelTransferSessionCreate
import platform.VideoToolbox.VTPixelTransferSessionInvalidate
import platform.VideoToolbox.VTPixelTransferSessionRef
import platform.VideoToolbox.VTPixelTransferSessionRefVar
import platform.VideoToolbox.VTPixelTransferSessionTransferImage
import platform.posix.memcpy

/**
 * Turns one camera sample into the JPEG the Mac gets — the iOS counterpart of Android's
 * `JpegFrameEncoder`. The sample is already upright (the output connection's `videoRotationAngle`)
 * and NOT mirrored, even from the front camera, so the Mac shows what others see; this only scales
 * it to the demanded size ([frameSize]) and encodes it.
 *
 * Memory: 30 times a second, so the per-frame path uses only Core Foundation / Core Video /
 * VideoToolbox / ImageIO objects that are released explicitly before [encode] returns — no
 * Objective-C object that Kotlin would keep alive until its garbage collector runs (which would pin
 * the camera's pixel buffers and a decoded bitmap per frame). The camera's buffer is only read, by
 * `VTPixelTransferSession`, which scales both axes to exactly [frameSize] (no edge row outside the
 * image) into one reused BGRA buffer; that becomes a `CGImage` and then a JPEG in a `CFData`.
 *
 * Runs on the capture session's video queue only (one instance per session). [close] frees the
 * reused objects; an encoder that is closed encodes nothing.
 */
@OptIn(ExperimentalForeignApi::class)
internal class WebcamJpegEncoder(quality: Int = WebcamRules.JPEG_QUALITY) {
    private var closed = false
    private var transfer: VTPixelTransferSessionRef? = null
    private var scaled: CVPixelBufferRef? = null
    private var scaledSize: FrameSize? = null
    private val jpegType: CFStringRef? = CFStringCreateWithCString(null, JPEG_UTI, kCFStringEncodingUTF8)
    private val jpegOptions: CFDictionaryRef? = jpegOptions(quality / FULL_QUALITY)

    fun encode(sample: CMSampleBufferRef?, demand: CameraDemand): ByteArray? {
        val pixels = CMSampleBufferGetImageBuffer(sample) ?: return null
        return encode(pixels, demand)
    }

    fun encode(pixels: CVPixelBufferRef, demand: CameraDemand): ByteArray? {
        if (closed) return null
        val width = CVPixelBufferGetWidth(pixels).toInt()
        val height = CVPixelBufferGetHeight(pixels).toInt()
        if (width <= 0 || height <= 0) return null
        val target = scaledBuffer(frameSize(width, height, rotationDegrees = 0, demand = demand)) ?: return null
        val session = transferSession() ?: return null
        if (VTPixelTransferSessionTransferImage(session, pixels, target) != NO_ERR) return null
        return jpeg(target)
    }

    /** Video queue, after the last [encode]. Idempotent. */
    fun close() {
        if (closed) return
        closed = true
        transfer?.let {
            VTPixelTransferSessionInvalidate(it)
            CFRelease(it)
        }
        transfer = null
        scaled?.let(::CVPixelBufferRelease)
        scaled = null
        jpegType?.let(::CFRelease)
        jpegOptions?.let(::CFRelease)
    }

    private fun transferSession(): VTPixelTransferSessionRef? {
        transfer?.let { return it }
        return memScoped {
            val out = alloc<VTPixelTransferSessionRefVar>()
            if (VTPixelTransferSessionCreate(null, out.ptr) != NO_ERR) return@memScoped null
            out.value
        }.also { transfer = it }
    }

    /** One BGRA buffer, recreated only when the frame size changes (a new demand or a rotation). */
    private fun scaledBuffer(size: FrameSize): CVPixelBufferRef? {
        if (size == scaledSize) scaled?.let { return it }
        scaled?.let(::CVPixelBufferRelease)
        scaled = null
        scaledSize = null
        val created = memScoped {
            val out = alloc<CVPixelBufferRefVar>()
            val status = CVPixelBufferCreate(null, size.width.convert(), size.height.convert(), kCVPixelFormatType_32BGRA, null, out.ptr)
            if (status != kCVReturnSuccess) return@memScoped null
            out.value
        } ?: return null
        scaled = created
        scaledSize = size
        return created
    }

    private fun jpeg(pixels: CVPixelBufferRef): ByteArray? {
        val image = memScoped {
            val out = alloc<CGImageRefVar>()
            if (VTCreateCGImageFromCVPixelBuffer(pixels, null, out.ptr) != NO_ERR) return@memScoped null
            out.value
        } ?: return null
        val data = CFDataCreateMutable(null, 0)
        val destination = data?.let { CGImageDestinationCreateWithData(it, jpegType, 1u, null) }
        try {
            if (data == null || destination == null) return null
            CGImageDestinationAddImage(destination, image, jpegOptions)
            return if (CGImageDestinationFinalize(destination)) data.toByteArray() else null
        } finally {
            destination?.let(::CFRelease)
            data?.let(::CFRelease)
            CGImageRelease(image)
        }
    }

    private companion object {
        const val FULL_QUALITY = 100.0
        const val JPEG_UTI = "public.jpeg"
        const val NO_ERR = 0 // OSStatus noErr
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun jpegOptions(quality: Double): CFDictionaryRef? = memScoped {
    val value = alloc<DoubleVar>().apply { this.value = quality }
    val number = CFNumberCreate(null, kCFNumberDoubleType, value.ptr) ?: return@memScoped null
    val options = CFDictionaryCreateMutable(null, 1, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
    CFDictionarySetValue(options, kCGImageDestinationLossyCompressionQuality, number)
    CFRelease(number) // the dictionary holds it now
    options
}

@OptIn(ExperimentalForeignApi::class)
private fun platform.CoreFoundation.CFDataRef.toByteArray(): ByteArray {
    val size = CFDataGetLength(this).toInt()
    val bytes = ByteArray(size)
    val source = CFDataGetBytePtr(this)
    if (size > 0 && source != null) bytes.usePinned { memcpy(it.addressOf(0), source, size.convert()) }
    return bytes
}
