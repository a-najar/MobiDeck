import CoreMediaIO
import CoreVideo
import Foundation
import IOKit.audio
import os.log

// Structure follows Apple's "Camera Extension" Xcode template:
// ProviderSource → DeviceSource (owns the timer and frames) → StreamSource (formats/properties).

private let log = Logger(subsystem: "dev.youdroid.mobideck.camera", category: "extension")

/// Stable IDs so apps remember the selected camera across launches and reinstalls.
private enum CameraIDs {
    static let device = UUID(uuidString: "7D1A4C1E-3B8E-4D52-9C1D-5E0B7A6F2C01")!
    static let stream = UUID(uuidString: "7D1A4C1E-3B8E-4D52-9C1D-5E0B7A6F2C02")!
}

/// Frames older than this are considered stale and the placeholder is shown instead.
private let staleFrameNanoseconds: UInt64 = 1_500_000_000

// MARK: - Device

final class MobiDeckCameraDeviceSource: NSObject, CMIOExtensionDeviceSource {

    private(set) var device: CMIOExtensionDevice!
    private var streamSource: MobiDeckCameraStreamSource!

    private let timerQueue = DispatchQueue(label: "dev.youdroid.mobideck.camera.timer", qos: .userInteractive,
                                           autoreleaseFrequency: .workItem, target: .global(qos: .userInteractive))
    private let decodeQueue = DispatchQueue(label: "dev.youdroid.mobideck.camera.decode", qos: .userInitiated,
                                            autoreleaseFrequency: .workItem)

    private let descriptions: [CMFormatDescription]
    private let server: CameraServer

    // State below is guarded by `lock`.
    private let lock = NSLock()
    private var activeFormatIndex = 0
    private var factory: PixelBufferFactory?
    private var placeholder: CVPixelBuffer?
    private var latestFrame: CVPixelBuffer?
    private var latestFrameAt: UInt64 = 0
    private var clientConnected = false
    private var pendingJPEG: Data?
    private var decoding = false
    private var streamingCounter = 0
    private var timer: DispatchSourceTimer?

    init(localizedName: String) {
        descriptions = CameraFormat.all.map { format in
            var description: CMFormatDescription?
            CMVideoFormatDescriptionCreate(allocator: kCFAllocatorDefault, codecType: kCVPixelFormatType_32BGRA,
                                           width: Int32(format.width), height: Int32(format.height),
                                           extensions: nil, formatDescriptionOut: &description)
            return description!
        }
        server = CameraServer(initialDemand: DemandMessage(want: false, width: CameraFormat.all[0].width,
                                                           height: CameraFormat.all[0].height,
                                                           fps: CameraFormat.frameRate))
        super.init()

        device = CMIOExtensionDevice(localizedName: localizedName, deviceID: CameraIDs.device,
                                     legacyDeviceID: nil, source: self)
        let frameDuration = CMTime(value: 1, timescale: CMTimeScale(CameraFormat.frameRate))
        let streamFormats = descriptions.map {
            CMIOExtensionStreamFormat(formatDescription: $0, maxFrameDuration: frameDuration,
                                      minFrameDuration: frameDuration, validFrameDurations: nil)
        }
        streamSource = MobiDeckCameraStreamSource(localizedName: "MobiDeck Camera.Video", streamID: CameraIDs.stream,
                                                  streamFormats: streamFormats, device: device)
        do {
            try device.addStream(streamSource.stream)
        } catch {
            fatalError("Failed to add stream: \(error.localizedDescription)")
        }

        applyFormat(index: 0)
        wireServer()
        server.start()
    }

    // MARK: Server → frames

    private func wireServer() {
        server.onClientChange = { [weak self] connected in
            guard let self else { return }
            self.lock.locked {
                self.clientConnected = connected
                if !connected { self.latestFrame = nil }
            }
            log.info("companion \(connected ? "connected" : "disconnected", privacy: .public)")
        }
        server.onSourceChange = { source in
            log.info("source: \(source ?? "none", privacy: .public)")
        }
        server.onJPEG = { [weak self] jpeg in self?.enqueue(jpeg) }
    }

    /// Keeps only the newest JPEG while a decode is in flight, so a slow decode never builds a backlog.
    private func enqueue(_ jpeg: Data) {
        let shouldStart: Bool = lock.locked {
            pendingJPEG = jpeg
            if decoding { return false }
            decoding = true
            return true
        }
        if shouldStart { decodeQueue.async { [weak self] in self?.drainDecodes() } }
    }

    private func drainDecodes() {
        while true {
            let next: (Data, PixelBufferFactory?)? = lock.locked {
                guard let jpeg = pendingJPEG else {
                    decoding = false
                    return nil
                }
                pendingJPEG = nil
                return (jpeg, factory)
            }
            guard let (jpeg, factory) = next else { return }
            guard let factory, let image = FrameRenderer.decodeJPEG(jpeg), let buffer = factory.makeBuffer(),
                  FrameRenderer.render(image: image, into: buffer) else {
                log.error("dropped undecodable frame (\(jpeg.count) bytes)")
                continue
            }
            lock.locked {
                // Discard if the active format changed while decoding.
                guard self.factory === factory else { return }
                latestFrame = buffer
                latestFrameAt = DispatchTime.now().uptimeNanoseconds
            }
        }
    }

    // MARK: Formats

    func applyFormat(index: Int) {
        guard CameraFormat.all.indices.contains(index) else { return }
        let format = CameraFormat.all[index]
        let newFactory = PixelBufferFactory(format: format)
        let newPlaceholder = newFactory?.makeBuffer()
        if let newPlaceholder { FrameRenderer.renderPlaceholder(into: newPlaceholder) }
        let demand: DemandMessage = lock.locked {
            activeFormatIndex = index
            factory = newFactory
            placeholder = newPlaceholder
            latestFrame = nil
            return currentDemandLocked()
        }
        server.updateDemand(demand)
    }

    var currentFormatIndex: Int { lock.locked { activeFormatIndex } }

    private func currentDemandLocked() -> DemandMessage {
        let format = CameraFormat.all[activeFormatIndex]
        return DemandMessage(want: streamingCounter > 0, width: format.width, height: format.height,
                             fps: CameraFormat.frameRate)
    }

    // MARK: CMIOExtensionDeviceSource

    var availableProperties: Set<CMIOExtensionProperty> {
        [.deviceTransportType, .deviceModel]
    }

    func deviceProperties(forProperties properties: Set<CMIOExtensionProperty>) throws -> CMIOExtensionDeviceProperties {
        let deviceProperties = CMIOExtensionDeviceProperties(dictionary: [:])
        if properties.contains(.deviceTransportType) {
            deviceProperties.transportType = kIOAudioDeviceTransportTypeVirtual
        }
        if properties.contains(.deviceModel) {
            deviceProperties.model = "MobiDeck Camera"
        }
        return deviceProperties
    }

    func setDeviceProperties(_ deviceProperties: CMIOExtensionDeviceProperties) throws {}

    // MARK: Streaming

    func startStreaming() {
        let (demand, startTimer): (DemandMessage, Bool) = lock.locked {
            streamingCounter += 1
            return (currentDemandLocked(), self.timer == nil)
        }
        server.updateDemand(demand)
        guard startTimer else { return }

        // Not named `timer`: a local declared after the closure above that reads the `timer` property is
        // "captured before it is declared" for Swift 6.2 (Xcode 26), which resolves the name to the local.
        let frameTimer = DispatchSource.makeTimerSource(flags: .strict, queue: timerQueue)
        frameTimer.schedule(deadline: .now(), repeating: 1.0 / Double(CameraFormat.frameRate),
                            leeway: .milliseconds(1))
        frameTimer.setEventHandler { [weak self] in self?.tick() }
        lock.locked { self.timer = frameTimer }
        frameTimer.resume()
    }

    func stopStreaming() {
        let (demand, timerToCancel): (DemandMessage, DispatchSourceTimer?) = lock.locked {
            streamingCounter = max(0, streamingCounter - 1)
            var cancel: DispatchSourceTimer?
            if streamingCounter == 0 {
                cancel = timer
                timer = nil
            }
            return (currentDemandLocked(), cancel)
        }
        timerToCancel?.cancel()
        server.updateDemand(demand)
    }

    private func tick() {
        let (buffer, formatIndex): (CVPixelBuffer?, Int) = lock.locked {
            let now = DispatchTime.now().uptimeNanoseconds
            let fresh = clientConnected && latestFrame != nil && now &- latestFrameAt <= staleFrameNanoseconds
            return (fresh ? latestFrame : placeholder, activeFormatIndex)
        }
        guard let buffer else { return }

        var timing = CMSampleTimingInfo()
        timing.presentationTimeStamp = CMClockGetTime(CMClockGetHostTimeClock())
        timing.duration = CMTime(value: 1, timescale: CMTimeScale(CameraFormat.frameRate))
        var sampleBuffer: CMSampleBuffer?
        let status = CMSampleBufferCreateForImageBuffer(
            allocator: kCFAllocatorDefault, imageBuffer: buffer, dataReady: true,
            makeDataReadyCallback: nil, refcon: nil, formatDescription: descriptions[formatIndex],
            sampleTiming: &timing, sampleBufferOut: &sampleBuffer)
        guard status == noErr, let sampleBuffer else {
            log.error("sample buffer creation failed: \(status)")
            return
        }
        streamSource.stream.send(sampleBuffer, discontinuity: [],
                                 hostTimeInNanoseconds: UInt64(timing.presentationTimeStamp.seconds * Double(NSEC_PER_SEC)))
    }
}

// MARK: - Stream

final class MobiDeckCameraStreamSource: NSObject, CMIOExtensionStreamSource {

    private(set) var stream: CMIOExtensionStream!
    let device: CMIOExtensionDevice
    private let streamFormats: [CMIOExtensionStreamFormat]

    init(localizedName: String, streamID: UUID, streamFormats: [CMIOExtensionStreamFormat], device: CMIOExtensionDevice) {
        self.device = device
        self.streamFormats = streamFormats
        super.init()
        stream = CMIOExtensionStream(localizedName: localizedName, streamID: streamID, direction: .source,
                                     clockType: .hostTime, source: self)
    }

    private var deviceSource: MobiDeckCameraDeviceSource? {
        device.source as? MobiDeckCameraDeviceSource
    }

    var formats: [CMIOExtensionStreamFormat] { streamFormats }

    var availableProperties: Set<CMIOExtensionProperty> {
        [.streamActiveFormatIndex, .streamFrameDuration]
    }

    func streamProperties(forProperties properties: Set<CMIOExtensionProperty>) throws -> CMIOExtensionStreamProperties {
        let streamProperties = CMIOExtensionStreamProperties(dictionary: [:])
        if properties.contains(.streamActiveFormatIndex) {
            streamProperties.activeFormatIndex = deviceSource?.currentFormatIndex ?? 0
        }
        if properties.contains(.streamFrameDuration) {
            streamProperties.frameDuration = CMTime(value: 1, timescale: CMTimeScale(CameraFormat.frameRate))
        }
        return streamProperties
    }

    func setStreamProperties(_ streamProperties: CMIOExtensionStreamProperties) throws {
        if let index = streamProperties.activeFormatIndex {
            guard streamFormats.indices.contains(index) else {
                log.error("invalid format index \(index)")
                return
            }
            deviceSource?.applyFormat(index: index)
        }
    }

    func authorizedToStartStream(for client: CMIOExtensionClient) -> Bool { true }

    func startStream() throws {
        deviceSource?.startStreaming()
    }

    func stopStream() throws {
        deviceSource?.stopStreaming()
    }
}

// MARK: - Provider

final class MobiDeckCameraProviderSource: NSObject, CMIOExtensionProviderSource {

    private(set) var provider: CMIOExtensionProvider!
    private var deviceSource: MobiDeckCameraDeviceSource!

    init(clientQueue: DispatchQueue?) {
        super.init()
        provider = CMIOExtensionProvider(source: self, clientQueue: clientQueue)
        deviceSource = MobiDeckCameraDeviceSource(localizedName: "MobiDeck Camera")
        do {
            try provider.addDevice(deviceSource.device)
        } catch {
            fatalError("Failed to add device: \(error.localizedDescription)")
        }
    }

    func connect(to client: CMIOExtensionClient) throws {}

    func disconnect(from client: CMIOExtensionClient) {}

    var availableProperties: Set<CMIOExtensionProperty> { [.providerManufacturer] }

    func providerProperties(forProperties properties: Set<CMIOExtensionProperty>) throws -> CMIOExtensionProviderProperties {
        let providerProperties = CMIOExtensionProviderProperties(dictionary: [:])
        if properties.contains(.providerManufacturer) {
            providerProperties.manufacturer = "MobiDeck"
        }
        return providerProperties
    }

    func setProviderProperties(_ providerProperties: CMIOExtensionProviderProperties) throws {}
}

private extension NSLock {
    /// `NSLocking.withLock` needs macOS 14; this target runs on 13+.
    func locked<T>(_ body: () throws -> T) rethrows -> T {
        lock()
        defer { unlock() }
        return try body()
    }
}
