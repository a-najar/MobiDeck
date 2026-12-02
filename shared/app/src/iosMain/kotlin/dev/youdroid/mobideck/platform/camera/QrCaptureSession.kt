package dev.youdroid.mobideck.platform.camera

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureMetadataOutput
import platform.AVFoundation.AVCaptureMetadataOutputObjectsDelegateProtocol
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureSessionPresetHigh
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMetadataMachineReadableCodeObject
import platform.AVFoundation.AVMetadataObjectTypeQRCode
import platform.CoreGraphics.CGRectMake
import platform.QuartzCore.CATransaction
import platform.UIKit.UIColor
import platform.UIKit.UIInterfaceOrientationLandscapeLeft
import platform.UIKit.UIInterfaceOrientationLandscapeRight
import platform.UIKit.UIInterfaceOrientationPortraitUpsideDown
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create

/**
 * Back camera → `AVCaptureMetadataOutput` (QR only) → [onText] on the main thread, once per distinct code.
 *
 * Session configuration and start/stop run on a private serial queue, as Apple requires:
 * `startRunning` blocks. On a device without a camera (the simulator) the preview stays black
 * and nothing is reported — the user can still type the address.
 */
@OptIn(ExperimentalForeignApi::class)
internal class QrCaptureSession(private val onText: (String) -> Unit) {
    private val session = AVCaptureSession()
    private val sessionQueue = dispatch_queue_create("dev.youdroid.mobideck.qr-session", null)
    private val filter = DistinctCodeFilter() // touched only on the main queue (delegate queue)

    /**
     * Main-thread only. Metadata already queued on the main queue when [stop] runs, or produced
     * before `stopRunning` gets its turn on [sessionQueue], must not reach [onText]: the scanner
     * may already be gone (Cancel tapped while a code was in view).
     */
    private var active = false
    private val delegate = MetadataDelegate { text -> if (active && filter.accept(text)) onText(text) }
    private var configured = false // touched only on sessionQueue

    val previewView: UIView = CameraPreviewView(AVCaptureVideoPreviewLayer(session = session))

    fun start() {
        active = true
        dispatch_async(sessionQueue) {
            if (!configured) configured = configure()
            if (configured && !session.running) session.startRunning()
        }
    }

    fun stop() {
        active = false
        dispatch_async(sessionQueue) {
            if (session.running) session.stopRunning()
        }
    }

    private fun configure(): Boolean {
        val device = AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo) ?: return false
        val input = AVCaptureDeviceInput.deviceInputWithDevice(device, error = null) ?: return false
        val output = AVCaptureMetadataOutput()
        session.beginConfiguration()
        try {
            if (session.canSetSessionPreset(AVCaptureSessionPresetHigh)) session.sessionPreset = AVCaptureSessionPresetHigh
            if (!session.canAddInput(input) || !session.canAddOutput(output)) return false
            session.addInput(input)
            session.addOutput(output)
            // Types can only be set once the output is attached to a session with a camera input.
            output.setMetadataObjectsDelegate(delegate, queue = dispatch_get_main_queue())
            output.metadataObjectTypes = listOf(AVMetadataObjectTypeQRCode)
        } finally {
            session.commitConfiguration()
        }
        return true
    }
}

private class MetadataDelegate(
    private val onText: (String) -> Unit,
) : NSObject(), AVCaptureMetadataOutputObjectsDelegateProtocol {
    override fun captureOutput(
        output: AVCaptureOutput,
        didOutputMetadataObjects: List<*>,
        fromConnection: AVCaptureConnection,
    ) {
        didOutputMetadataObjects
            .filterIsInstance<AVMetadataMachineReadableCodeObject>()
            .firstNotNullOfOrNull { it.stringValue }
            ?.let(onText)
    }
}

/** Keeps the preview layer the size of the view (Compose resizes the view, not the layer). */
@OptIn(ExperimentalForeignApi::class)
private class CameraPreviewView(
    private val previewLayer: AVCaptureVideoPreviewLayer,
) : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    init {
        backgroundColor = UIColor.blackColor
        previewLayer.videoGravity = AVLayerVideoGravityResizeAspectFill
        layer.addSublayer(previewLayer)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        // No implicit animation: the layer should follow the view's size immediately.
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        previewLayer.frame = bounds
        CATransaction.commit()
        alignPreviewWithInterface()
    }

    /**
     * The preview layer does not follow the interface orientation by itself; without this the
     * picture is sideways in landscape (where the deck mostly lives). A rotation changes the
     * view's bounds, so [layoutSubviews] runs and re-aligns it.
     */
    private fun alignPreviewWithInterface() {
        val connection = previewLayer.connection ?: return
        val orientation = window?.windowScene?.interfaceOrientation ?: return
        val angle = when (orientation) {
            UIInterfaceOrientationLandscapeRight -> 0.0
            UIInterfaceOrientationLandscapeLeft -> 180.0
            UIInterfaceOrientationPortraitUpsideDown -> 270.0
            else -> 90.0 // portrait (and unknown)
        }
        if (connection.videoRotationAngle != angle && connection.isVideoRotationAngleSupported(angle)) {
            connection.videoRotationAngle = angle
        }
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        alignPreviewWithInterface()
    }
}
