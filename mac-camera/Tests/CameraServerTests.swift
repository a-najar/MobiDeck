import Darwin
import Network
import XCTest

/// Exercises the real `CameraServer` over loopback TCP on an ephemeral port (never 7719).
final class CameraServerTests: XCTestCase {

    private var server: CameraServer!
    private var port: UInt16 = 0
    private let events = EventLog()

    override func setUpWithError() throws {
        server = CameraServer(port: 0, initialDemand: DemandMessage(want: false, width: 1280, height: 720, fps: 30),
                              retryDelay: 0.2)
        let ready = expectation(description: "listening")
        var readyPort: UInt16 = 0
        server.onReady = { port in
            readyPort = port
            ready.fulfill()
        }
        server.onClientChange = { [events] connected in events.add("client:\(connected)") }
        server.onSourceChange = { [events] source in events.add("source:\(source ?? "nil")") }
        server.onJPEG = { [events] jpeg in events.add("jpeg:\(jpeg.count)") }
        server.start()
        wait(for: [ready], timeout: 5)
        port = readyPort
        XCTAssertNotEqual(port, 0)
        XCTAssertNotEqual(port, CameraServer.defaultPort)
    }

    override func tearDown() {
        server.stop()
        server = nil
    }

    func testSendsDemandOnConnectAndAcceptsHelloFramesAndSource() throws {
        let client = try TestClient(port: port)
        defer { client.close() }

        let first = try XCTUnwrap(client.nextMessage(timeout: 3))
        XCTAssertEqual(first.type, WireType.demand)
        XCTAssertEqual(try JSONDecoder().decode(DemandMessage.self, from: first.payload),
                       DemandMessage(want: false, width: 1280, height: 720, fps: 30))

        client.send(WireType.control, Data("{\"hello\":\"mobideck\",\"v\":1}".utf8))
        client.send(WireType.control, Data("{\"source\":\"Pixel 9\"}".utf8))
        client.send(WireType.jpegFrame, Data(repeating: 0xAB, count: 1234))
        client.send(WireType.control, Data("{\"source\":null}".utf8))
        XCTAssertTrue(events.waitFor(["client:true", "source:Pixel 9", "jpeg:1234", "source:nil"]), events.all.description)

        server.updateDemand(DemandMessage(want: true, width: 1920, height: 1080, fps: 30))
        let pushed = try XCTUnwrap(client.nextMessage(timeout: 3))
        XCTAssertEqual(try JSONDecoder().decode(DemandMessage.self, from: pushed.payload),
                       DemandMessage(want: true, width: 1920, height: 1080, fps: 30))

        client.close()
        XCTAssertTrue(events.waitFor(["client:false"]))
    }

    func testFrameBeforeHelloClosesConnection() throws {
        let client = try TestClient(port: port)
        _ = client.nextMessage(timeout: 3)
        client.send(WireType.jpegFrame, Data(repeating: 1, count: 10))
        XCTAssertTrue(client.waitForClose(timeout: 3))
        XCTAssertFalse(events.all.contains("jpeg:10"))
        XCTAssertFalse(events.all.contains("client:true"))
    }

    func testWrongHelloClosesConnection() throws {
        for hello in ["{\"hello\":\"mobideck\",\"v\":2}", "{\"hello\":\"nope\",\"v\":1}", "{\"source\":\"x\"}", "garbage"] {
            let client = try TestClient(port: port)
            _ = client.nextMessage(timeout: 3)
            client.send(WireType.control, Data(hello.utf8))
            XCTAssertTrue(client.waitForClose(timeout: 3), hello)
        }
        XCTAssertFalse(events.all.contains("client:true"))
    }

    func testOversizedFrameClosesConnection() throws {
        let client = try TestClient(port: port)
        _ = client.nextMessage(timeout: 3)
        client.send(WireType.control, Data("{\"hello\":\"mobideck\",\"v\":1}".utf8))
        XCTAssertTrue(events.waitFor(["client:true"]))
        let tooBig = UInt32(WireFrameParser.maxPayload + 1)
        client.sendRaw(Data([0x01, UInt8(tooBig >> 24), UInt8((tooBig >> 16) & 0xFF), UInt8((tooBig >> 8) & 0xFF), UInt8(tooBig & 0xFF)]))
        XCTAssertTrue(client.waitForClose(timeout: 3))
        XCTAssertTrue(events.waitFor(["client:false"]))
    }

    func testNewConnectionReplacesOld() throws {
        let first = try TestClient(port: port)
        _ = first.nextMessage(timeout: 3)
        first.send(WireType.control, Data("{\"hello\":\"mobideck\",\"v\":1}".utf8))
        XCTAssertTrue(events.waitFor(["client:true"]))

        let second = try TestClient(port: port)
        defer { second.close() }
        XCTAssertNotNil(second.nextMessage(timeout: 3))
        XCTAssertTrue(first.waitForClose(timeout: 3), "old client must be dropped")
        XCTAssertTrue(events.waitFor(["client:false"]))

        second.send(WireType.control, Data("{\"hello\":\"mobideck\",\"v\":1}".utf8))
        second.send(WireType.jpegFrame, Data(repeating: 2, count: 77))
        XCTAssertTrue(events.waitFor(["jpeg:77"]))
    }

    func testUnknownMessageTypeAfterHelloIsIgnored() throws {
        let client = try TestClient(port: port)
        defer { client.close() }
        _ = client.nextMessage(timeout: 3)
        client.send(WireType.control, Data("{\"hello\":\"mobideck\",\"v\":1}".utf8))
        client.send(0x7F, Data([1, 2, 3]))
        client.send(WireType.jpegFrame, Data(repeating: 3, count: 5))
        XCTAssertTrue(events.waitFor(["client:true", "jpeg:5"]))
    }

    func testIsNotReachableOnNonLoopbackAddress() throws {
        guard let lanAddress = Self.firstNonLoopbackIPv4() else {
            throw XCTSkip("no non-loopback IPv4 interface")
        }
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        XCTAssertGreaterThanOrEqual(fd, 0)
        defer { close(fd) }
        var address = sockaddr_in()
        address.sin_family = sa_family_t(AF_INET)
        address.sin_port = port.bigEndian
        address.sin_addr = lanAddress
        var timeout = timeval(tv_sec: 2, tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        let result = withUnsafePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) }
        }
        XCTAssertNotEqual(result, 0, "listener must not accept on the LAN address")
    }

    func testLoopbackClassification() {
        XCTAssertTrue(CameraServer.isLoopback(.hostPort(host: "127.0.0.1", port: 1)))
        XCTAssertTrue(CameraServer.isLoopback(.hostPort(host: "::1", port: 1)))
        XCTAssertFalse(CameraServer.isLoopback(.hostPort(host: "192.168.1.20", port: 1)))
        XCTAssertFalse(CameraServer.isLoopback(.hostPort(host: "10.0.0.1", port: 1)))
    }

    /// Runs the committed `tools/test-client.swift` script against this in-process server.
    func testCommittedTestClientScript() throws {
        let script = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("tools/test-client.swift")
        guard FileManager.default.fileExists(atPath: script.path) else { throw XCTSkip("script not found") }

        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/xcrun")
        process.arguments = ["swift", script.path, "--port", String(port), "--frames", "5"]
        let output = Pipe()
        process.standardOutput = output
        process.standardError = output
        try process.run()

        // Mimic the camera: once frames start flowing, an app "starts streaming".
        XCTAssertTrue(events.waitFor(["client:true"], timeout: 90), "script never connected")
        server.updateDemand(DemandMessage(want: true, width: 1280, height: 720, fps: 30))

        let deadline = Date().addingTimeInterval(60)
        while process.isRunning && Date() < deadline { Thread.sleep(forTimeInterval: 0.1) }
        if process.isRunning { process.terminate() }
        let text = String(data: output.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8) ?? ""
        print("---- test-client.swift output ----\n\(text)----")
        XCTAssertEqual(process.terminationStatus, 0, text)
        XCTAssertTrue(text.contains("\"want\":false"), text)
        XCTAssertTrue(text.contains("\"want\":true"), text)
        XCTAssertEqual(events.all.filter { $0.hasPrefix("jpeg:") }.count, 5)
        XCTAssertTrue(events.all.contains("source:Test Phone"))
    }

    private static func firstNonLoopbackIPv4() -> in_addr? {
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0 else { return nil }
        defer { freeifaddrs(head) }
        var cursor = head
        while let entry = cursor {
            defer { cursor = entry.pointee.ifa_next }
            guard let addr = entry.pointee.ifa_addr, addr.pointee.sa_family == sa_family_t(AF_INET),
                  entry.pointee.ifa_flags & UInt32(IFF_LOOPBACK) == 0,
                  entry.pointee.ifa_flags & UInt32(IFF_UP) != 0 else { continue }
            return addr.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr }
        }
        return nil
    }
}

// MARK: - Helpers

/// Thread-safe ordered log of server callbacks.
final class EventLog {
    private let lock = NSLock()
    private var events: [String] = []

    var all: [String] {
        lock.lock(); defer { lock.unlock() }
        return events
    }

    func add(_ event: String) {
        lock.lock(); events.append(event); lock.unlock()
    }

    /// Waits until `expected` appears as an ordered subsequence of the log.
    func waitFor(_ expected: [String], timeout: TimeInterval = 3) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        repeat {
            var index = 0
            for event in all where index < expected.count && event == expected[index] { index += 1 }
            if index == expected.count { return true }
            Thread.sleep(forTimeInterval: 0.01)
        } while Date() < deadline
        return false
    }
}

/// Minimal blocking client built on Network.framework.
final class TestClient {
    private let connection: NWConnection
    private let queue = DispatchQueue(label: "test-client")
    private let lock = NSLock()
    private var parser = WireFrameParser()
    private var inbox: [WireMessage] = []
    private var closed = false
    private let signal = DispatchSemaphore(value: 0)

    init(port: UInt16) throws {
        connection = NWConnection(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: port)!, using: .tcp)
        let ready = DispatchSemaphore(value: 0)
        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .ready: ready.signal()
            case .failed, .cancelled: self?.markClosed()
            default: break
            }
        }
        connection.start(queue: queue)
        guard ready.wait(timeout: .now() + 3) == .success else { throw NSError(domain: "TestClient", code: 1) }
        receive()
    }

    func send(_ type: UInt8, _ payload: Data) { sendRaw(WireFrameParser.encode(type: type, payload: payload)) }

    func sendRaw(_ data: Data) { connection.send(content: data, completion: .contentProcessed { _ in }) }

    func close() { connection.cancel() }

    func nextMessage(timeout: TimeInterval) -> WireMessage? {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            lock.lock()
            if !inbox.isEmpty {
                let message = inbox.removeFirst()
                lock.unlock()
                return message
            }
            lock.unlock()
            _ = signal.wait(timeout: .now() + 0.05)
        }
        return nil
    }

    func waitForClose(timeout: TimeInterval) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            lock.lock(); let isClosed = closed; lock.unlock()
            if isClosed { return true }
            _ = signal.wait(timeout: .now() + 0.05)
        }
        return false
    }

    private func markClosed() {
        lock.lock(); closed = true; lock.unlock()
        signal.signal()
    }

    private func receive() {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, isComplete, error in
            guard let self else { return }
            if let data, !data.isEmpty, let messages = try? self.parser.append(data) {
                self.lock.lock(); self.inbox += messages; self.lock.unlock()
                self.signal.signal()
            }
            if isComplete || error != nil {
                self.markClosed()
                return
            }
            self.receive()
        }
    }
}
