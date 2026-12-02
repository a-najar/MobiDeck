import Foundation
import Network
import os.log

/// Loopback-only TCP server the MobiDeck desktop companion connects to.
///
/// - Binds 127.0.0.1 only (never all interfaces) and rejects any non-loopback peer.
/// - One client at a time: a new connection replaces the previous one.
/// - The first message must be the `hello` control; anything else closes the connection.
///
/// All callbacks run on ``queue``.
final class CameraServer {
    static let defaultPort: UInt16 = 7719

    let queue = DispatchQueue(label: "dev.youdroid.mobideck.camera.server")

    /// A JPEG frame arrived from the handshaken client.
    var onJPEG: ((Data) -> Void)?
    /// `{"source": …}` arrived, or the client went away (`nil`).
    var onSourceChange: ((String?) -> Void)?
    /// A client completed the handshake (`true`) or the handshaken client disconnected (`false`).
    var onClientChange: ((Bool) -> Void)?
    /// The listener is accepting connections on the given (actual) port.
    var onReady: ((UInt16) -> Void)?

    private let requestedPort: UInt16
    private let retryDelay: TimeInterval
    private let log = Logger(subsystem: "dev.youdroid.mobideck.camera", category: "server")

    private var listener: NWListener?
    private var client: ClientSession?
    fileprivate private(set) var demand: DemandMessage
    private var running = false

    /// - Parameter port: TCP port on 127.0.0.1. Pass `0` for an ephemeral port (tests).
    init(port: UInt16 = CameraServer.defaultPort, initialDemand: DemandMessage, retryDelay: TimeInterval = 3) {
        self.requestedPort = port
        self.demand = initialDemand
        self.retryDelay = retryDelay
    }

    func start() {
        queue.async {
            guard !self.running else { return }
            self.running = true
            self.startListener()
        }
    }

    func stop() {
        queue.sync {
            running = false
            listener?.cancel()
            listener = nil
            if let client { drop(client) }
        }
    }

    /// Records the current demand and pushes it to the connected client (if any).
    func updateDemand(_ newDemand: DemandMessage) {
        queue.async {
            self.demand = newDemand
            self.client?.send(newDemand.wireData())
        }
    }

    // MARK: - Listener

    private func startListener() {
        let parameters = NWParameters.tcp
        parameters.allowLocalEndpointReuse = true
        parameters.acceptLocalOnly = true
        parameters.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback), port: NWEndpoint.Port(rawValue: requestedPort) ?? .any)

        let listener: NWListener
        do {
            listener = try NWListener(using: parameters)
        } catch {
            log.error("listener create failed: \(error.localizedDescription, privacy: .public)")
            scheduleRestart()
            return
        }
        self.listener = listener
        listener.newConnectionHandler = { [weak self] connection in self?.accept(connection) }
        listener.stateUpdateHandler = { [weak self, weak listener] state in
            guard let self, let listener, listener === self.listener else { return }
            switch state {
            case .ready:
                let port = listener.port?.rawValue ?? self.requestedPort
                self.log.info("listening on 127.0.0.1:\(port, privacy: .public)")
                self.onReady?(port)
            case .failed(let error):
                self.log.error("listener failed: \(error.localizedDescription, privacy: .public)")
                listener.cancel()
                self.listener = nil
                self.scheduleRestart()
            default:
                break
            }
        }
        listener.start(queue: queue)
    }

    private func scheduleRestart() {
        queue.asyncAfter(deadline: .now() + retryDelay) { [weak self] in
            guard let self, self.running, self.listener == nil else { return }
            self.startListener()
        }
    }

    // MARK: - Connections

    static func isLoopback(_ endpoint: NWEndpoint) -> Bool {
        guard case let .hostPort(host, _) = endpoint else { return false }
        switch host {
        case .ipv4(let address): return address.isLoopback
        case .ipv6(let address):
            if address.isLoopback { return true }
            // IPv4-mapped loopback (::ffff:127.0.0.1).
            if let v4 = address.asIPv4 { return v4.isLoopback }
            return false
        case .name(let name, _): return name == "localhost"
        @unknown default: return false
        }
    }

    private func accept(_ connection: NWConnection) {
        guard Self.isLoopback(connection.endpoint) else {
            log.error("rejected non-loopback peer")
            connection.cancel()
            return
        }
        if let previous = client { drop(previous) }
        let session = ClientSession(connection: connection, server: self)
        client = session
        session.start()
    }

    fileprivate func drop(_ session: ClientSession) {
        let wasCurrent = session === client
        let wasHandshaken = session.handshaken
        session.close()
        guard wasCurrent else { return }
        client = nil
        if wasHandshaken {
            onSourceChange?(nil)
            onClientChange?(false)
        }
    }

    fileprivate func handle(_ message: WireMessage, from session: ClientSession) {
        guard session === client else { return }
        if !session.handshaken {
            guard message.type == WireType.control,
                  case .hello(let version)? = ControlMessage.decode(message.payload),
                  version == ControlMessage.protocolVersion else {
                log.error("bad handshake, closing")
                drop(session)
                return
            }
            session.handshaken = true
            onClientChange?(true)
            return
        }
        switch message.type {
        case WireType.jpegFrame:
            onJPEG?(message.payload)
        case WireType.control:
            switch ControlMessage.decode(message.payload) {
            case .source(let name)?: onSourceChange?(name)
            case .hello?, .unknown?: break
            case nil:
                log.error("malformed control message, closing")
                drop(session)
            }
        default:
            // Unknown message types are skipped (framing is intact) for forward compatibility.
            break
        }
    }
}

/// One accepted connection. Only touched on the server queue.
private final class ClientSession {
    let connection: NWConnection
    weak var server: CameraServer?
    var parser = WireFrameParser()
    var handshaken = false
    private var closed = false

    init(connection: NWConnection, server: CameraServer) {
        self.connection = connection
        self.server = server
    }

    func start() {
        connection.stateUpdateHandler = { [weak self] state in
            guard let self, let server = self.server else { return }
            switch state {
            case .ready:
                // "Send on connect": the demand as it is right now.
                self.send(server.demand.wireData())
            case .failed, .cancelled:
                server.drop(self)
            default:
                break
            }
        }
        connection.start(queue: server!.queue)
        receive()
    }

    func send(_ data: Data) {
        guard !closed else { return }
        connection.send(content: data, completion: .contentProcessed { _ in })
    }

    func close() {
        guard !closed else { return }
        closed = true
        connection.cancel()
    }

    private func receive() {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 512 * 1024) { [weak self] data, _, isComplete, error in
            guard let self, !self.closed, let server = self.server else { return }
            if let data, !data.isEmpty {
                do {
                    for message in try self.parser.append(data) {
                        server.handle(message, from: self)
                        if self.closed { return }
                    }
                } catch {
                    server.drop(self)
                    return
                }
            }
            if isComplete || error != nil {
                server.drop(self)
                return
            }
            self.receive()
        }
    }
}
