package dev.youdroid.mobideck.platform.camera

import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.CameraFacing
import dev.youdroid.mobideck.domain.remote.WebcamFrameGate
import kotlin.concurrent.Volatile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureDevicePositionBack
import platform.AVFoundation.AVCaptureDevicePositionFront
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInWideAngleCamera
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureSessionPreset1280x720
import platform.AVFoundation.AVCaptureSessionPreset1920x1080
import platform.AVFoundation.AVCaptureSessionPreset640x480
import platform.AVFoundation.AVCaptureSessionPresetHigh
import platform.AVFoundation.AVCaptureSessionInterruptionReasonKey
import platform.AVFoundation.AVCaptureSessionInterruptionReasonVideoDeviceNotAvailableInBackground
import platform.AVFoundation.AVCaptureSessionRuntimeErrorNotification
import platform.AVFoundation.AVCaptureSessionWasInterruptedNotification
import platform.AVFoundation.AVCaptureVideoDataOutput
import platform.AVFoundation.AVCaptureVideoDataOutputSampleBufferDelegateProtocol
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.defaultDeviceWithDeviceType
import platform.CoreGraphics.CGRectMake
import platform.CoreMedia.CMSampleBufferRef
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.QuartzCore.CATransaction
import platform.UIKit.UIColor
import platform.UIKit.UIInterfaceOrientationPortrait
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create

/**
 * Webcam mode's camera on AVFoundation — the iOS counterpart of Android's CameraX binding plus
 * `WebcamAnalyzer`: `AVCaptureVideoDataOutput` → [WebcamJpegEncoder] → the [WebcamFrameGate].
 *
 * Threads:
 * - main: [start], [stopFrames], [release], [previewView] and [onFailed] (the only callback into Compose-land).
 * - `sessionQueue` (serial): every session (re)configuration and `startRunning`/`stopRunning`, as Apple
 *   requires (`startRunning` blocks). Being serial, a [release] always runs after an earlier [start].
 * - `videoQueue` (serial): sample buffers; reads [sink], asks the gate, encodes and delivers. The gate
 *   and `DeckRemote.sendCameraFrame` are thread-safe (the same contract Android's analyzer thread uses).
 *   Late frames are discarded by AVFoundation, so nothing is ever buffered here.
 *
 * Interruptions: another app taking the camera, a call, iPad multitasking and the like stop the
 * frames without an error, so they are reported through [onFailed] like a runtime error (the Mac
 * hears "stopped", the user sees why and can resume). Only the app going to the background is left
 * to AVFoundation, which resumes the session on return — as CameraX does on Android.
 *
 * One instance per composition of the preview; [release] frees the camera deterministically.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class WebcamCaptureSession(private val onFailed: () -> Unit) {

    /** Where frames go right now; null while no stream is wanted (between keys, after release). */
    private class FrameSink(val gate: WebcamFrameGate, val demand: CameraDemand)

    private val session = AVCaptureSession()
    private val sessionQueue = dispatch_queue_create("dev.youdroid.mobideck.webcam-session", null)
    private val videoQueue = dispatch_queue_create("dev.youdroid.mobideck.webcam-frames", null)
    private val output = AVCaptureVideoDataOutput()
    private val encoder = WebcamJpegEncoder() // video queue only
    private val delegate = SampleBufferDelegate(::onSample) // strong ref: AVFoundation may not keep it

    @Volatile private var sink: FrameSink? = null

    /** The interface's upright angle, written on main, applied on [sessionQueue]. */
    @Volatile private var rotationAngle = uprightRotationAngle(UIInterfaceOrientationPortrait)

    // sessionQueue only
    private var input: AVCaptureDeviceInput? = null
    private var inputFacing: CameraFacing? = null
    private var inputTier: WebcamCaptureTier? = null
    private var outputAdded = false

    // main only
    private var released = false
    private var observers: List<NSObjectProtocol> = emptyList()

    val previewView: UIView = WebcamPreviewView(AVCaptureVideoPreviewLayer(session = session), ::onInterfaceAngle)

    init {
        output.alwaysDiscardsLateVideoFrames = true
        output.setSampleBufferDelegate(delegate, queue = videoQueue)
        observers = listOf(
            observe(AVCaptureSessionRuntimeErrorNotification) { reportFailure() },
            observe(AVCaptureSessionWasInterruptedNotification) { note -> if (!note.isBackgroundInterruption()) reportFailure() },
        )
    }

    /** Main queue, so [onFailed] stays on the main thread. */
    private fun observe(name: String?, block: (NSNotification?) -> Unit): NSObjectProtocol =
        NSNotificationCenter.defaultCenter.addObserverForName(name, `object` = session, queue = NSOperationQueue.mainQueue, usingBlock = block)

    /** Main thread. Opens (or switches) the camera for [facing] at [demand]'s size and feeds [gate]. */
    fun start(facing: CameraFacing, demand: CameraDemand, gate: WebcamFrameGate) {
        if (released) return
        sink = FrameSink(gate, demand)
        val tier = webcamCaptureTier(demand)
        dispatch_async(sessionQueue) {
            if (!configure(facing, tier)) {
                dispatch_async(dispatch_get_main_queue()) { reportFailure() }
                return@dispatch_async
            }
            if (!session.running) session.startRunning()
        }
    }

    /** Main thread. No more frames to the current gate; the camera stays open for the next [start]. */
    fun stopFrames() {
        sink = null
    }

    /** Main thread. Stops the camera, detaches everything and drops the frame sink. Idempotent. */
    fun release() {
        if (released) return
        released = true
        sink = null
        observers.forEach(NSNotificationCenter.defaultCenter::removeObserver)
        observers = emptyList()
        dispatch_async(sessionQueue) {
            if (session.running) session.stopRunning()
            session.beginConfiguration()
            input?.let(session::removeInput)
            if (outputAdded) session.removeOutput(output)
            session.commitConfiguration()
            input = null
            outputAdded = false
            output.setSampleBufferDelegate(null, queue = null)
            // Serial video queue: runs after any sample already handed to it, and no new ones come.
            dispatch_async(videoQueue) { encoder.close() }
        }
    }

    private fun reportFailure() {
        if (!released) onFailed()
    }

    /** sessionQueue. Swaps the lens and preset only when they changed. False when the camera can't open. */
    private fun configure(facing: CameraFacing, tier: WebcamCaptureTier): Boolean {
        val current = input?.takeIf { inputFacing == facing }
        if (current != null && inputTier == tier) return true
        val newInput = current ?: openInput(facing) ?: return false // no such lens (or no camera: the simulator)
        session.beginConfiguration()
        try {
            if (newInput !== input) {
                input?.let(session::removeInput)
                input = null
                inputFacing = null
                if (!session.canAddInput(newInput)) return false
                session.addInput(newInput)
                input = newInput
                inputFacing = facing
            }
            if (!outputAdded) {
                if (!session.canAddOutput(output)) return false
                session.addOutput(output)
                outputAdded = true
            }
            session.sessionPreset = tier.preset().takeIf(session::canSetSessionPreset) ?: AVCaptureSessionPresetHigh
            inputTier = tier
            applyRotation()
        } finally {
            session.commitConfiguration()
        }
        return true
    }

    private fun openInput(facing: CameraFacing): AVCaptureDeviceInput? {
        val device = AVCaptureDevice.defaultDeviceWithDeviceType(
            AVCaptureDeviceTypeBuiltInWideAngleCamera,
            mediaType = AVMediaTypeVideo,
            position = facing.position(),
        ) ?: return null
        return AVCaptureDeviceInput.deviceInputWithDevice(device, error = null)
    }

    /** sessionQueue. Frames go out upright and never mirrored (the preview layer mirrors on its own). */
    private fun applyRotation() {
        val connection = output.connectionWithMediaType(AVMediaTypeVideo) ?: return
        val angle = rotationAngle
        if (connection.videoRotationAngle != angle && connection.isVideoRotationAngleSupported(angle)) {
            connection.videoRotationAngle = angle
        }
        if (connection.isVideoMirroringSupported()) {
            connection.automaticallyAdjustsVideoMirroring = false
            connection.videoMirrored = false
        }
    }

    /** Main thread, from the preview's layout: the interface rotated. */
    private fun onInterfaceAngle(angle: Double) {
        if (angle == rotationAngle) return
        rotationAngle = angle
        dispatch_async(sessionQueue) { if (outputAdded) applyRotation() }
    }

    /** videoQueue. */
    private fun onSample(sample: CMSampleBufferRef?) {
        val current = sink ?: return
        if (!current.gate.wantsFrame()) return // rate limit before spending time on encoding
        val jpeg = autoreleasepool { encoder.encode(sample, current.demand) } ?: return
        // The stream may have moved on (flip, new demand) while this frame was encoding.
        if (sink === current) current.gate.deliver(jpeg)
    }
}

private fun NSNotification?.isBackgroundInterruption(): Boolean =
    (this?.userInfo?.get(AVCaptureSessionInterruptionReasonKey) as? NSNumber)?.longValue ==
        AVCaptureSessionInterruptionReasonVideoDeviceNotAvailableInBackground

private fun CameraFacing.position() = when (this) {
    CameraFacing.Front -> AVCaptureDevicePositionFront
    CameraFacing.Back -> AVCaptureDevicePositionBack
}

private fun WebcamCaptureTier.preset() = when (this) {
    WebcamCaptureTier.Vga -> AVCaptureSessionPreset640x480
    WebcamCaptureTier.Hd720 -> AVCaptureSessionPreset1280x720
    WebcamCaptureTier.Hd1080 -> AVCaptureSessionPreset1920x1080
}

@OptIn(ExperimentalForeignApi::class)
private class SampleBufferDelegate(
    private val onSample: (CMSampleBufferRef?) -> Unit,
) : NSObject(), AVCaptureVideoDataOutputSampleBufferDelegateProtocol {
    override fun captureOutput(
        output: AVCaptureOutput,
        didOutputSampleBuffer: CMSampleBufferRef?,
        fromConnection: AVCaptureConnection,
    ) = onSample(didOutputSampleBuffer)
}

/**
 * The live preview: the whole picture (aspect-fit, like Android's FIT_CENTER), mirrored for the
 * front camera by the layer itself. Keeps the layer the view's size and upright for the interface,
 * and reports the upright angle to [onAngle] so the outgoing frames follow the same rotation.
 */
@OptIn(ExperimentalForeignApi::class)
private class WebcamPreviewView(
    private val previewLayer: AVCaptureVideoPreviewLayer,
    private val onAngle: (Double) -> Unit,
) : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    init {
        backgroundColor = UIColor.blackColor
        previewLayer.videoGravity = AVLayerVideoGravityResizeAspect
        layer.addSublayer(previewLayer)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true) // follow the view's size immediately
        previewLayer.frame = bounds
        CATransaction.commit()
        alignWithInterface()
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        alignWithInterface()
    }

    /** A rotation changes the bounds, so [layoutSubviews] runs and re-aligns. */
    private fun alignWithInterface() {
        val orientation = window?.windowScene?.interfaceOrientation ?: return
        val angle = uprightRotationAngle(orientation)
        previewLayer.connection?.let { connection ->
            if (connection.videoRotationAngle != angle && connection.isVideoRotationAngleSupported(angle)) {
                connection.videoRotationAngle = angle
            }
        }
        onAngle(angle)
    }
}
