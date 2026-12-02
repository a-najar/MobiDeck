import Foundation

/// Wire protocol between the MobiDeck desktop companion (client) and this camera extension (server).
///
/// Every message, in both directions, is `[1 byte type][4-byte big-endian length][payload]`.
/// A payload larger than ``WireFrameParser/maxPayload`` is a protocol violation and closes the connection.
enum WireType {
    /// client → extension: one JPEG-encoded video frame.
    static let jpegFrame: UInt8 = 0x01
    /// client → extension: a JSON control object (`hello`, `source`).
    static let control: UInt8 = 0x02
    /// extension → client: a JSON demand object (`want`, `width`, `height`, `fps`).
    static let demand: UInt8 = 0x10
}

struct WireMessage: Equatable {
    let type: UInt8
    let payload: Data
}

enum WireError: Error, Equatable {
    case payloadTooLarge(UInt32)
    case parserFailed
}

/// Incremental parser for the length-prefixed wire framing. Feed it whatever the socket delivers;
/// it returns every complete message and keeps the remainder buffered.
struct WireFrameParser {
    static let headerSize = 5
    static let maxPayload = 2 * 1024 * 1024

    private var bytes: [UInt8] = []
    private var failed = false

    /// Bytes buffered but not yet returned as a complete message.
    var bufferedByteCount: Int { bytes.count }

    mutating func append(_ data: Data) throws -> [WireMessage] {
        guard !failed else { throw WireError.parserFailed }
        bytes.append(contentsOf: data)

        var messages: [WireMessage] = []
        var offset = 0
        while bytes.count - offset >= Self.headerSize {
            let type = bytes[offset]
            let length = UInt32(bytes[offset + 1]) << 24
                | UInt32(bytes[offset + 2]) << 16
                | UInt32(bytes[offset + 3]) << 8
                | UInt32(bytes[offset + 4])
            guard length <= Self.maxPayload else {
                failed = true
                bytes.removeAll()
                throw WireError.payloadTooLarge(length)
            }
            let total = Self.headerSize + Int(length)
            guard bytes.count - offset >= total else { break }
            let start = offset + Self.headerSize
            messages.append(WireMessage(type: type, payload: Data(bytes[start..<(start + Int(length))])))
            offset += total
        }
        if offset > 0 { bytes.removeFirst(offset) }
        return messages
    }

    static func encode(type: UInt8, payload: Data) -> Data {
        precondition(payload.count <= maxPayload, "payload exceeds wire limit")
        var out = Data(capacity: headerSize + payload.count)
        let length = UInt32(payload.count)
        out.append(type)
        out.append(UInt8(truncatingIfNeeded: length >> 24))
        out.append(UInt8(truncatingIfNeeded: length >> 16))
        out.append(UInt8(truncatingIfNeeded: length >> 8))
        out.append(UInt8(truncatingIfNeeded: length))
        out.append(payload)
        return out
    }
}

/// A decoded 0x02 control payload.
enum ControlMessage: Equatable {
    /// `{"hello":"mobideck","v":1}` — only version 1 is accepted.
    case hello(version: Int)
    /// `{"source":"<phone name>"}` or `{"source":null}`.
    case source(String?)
    /// A well-formed JSON object we don't understand (ignored for forward compatibility).
    case unknown

    static let protocolVersion = 1

    /// Returns `nil` when the payload is not a JSON object (malformed → caller closes).
    static func decode(_ payload: Data) -> ControlMessage? {
        guard let object = try? JSONSerialization.jsonObject(with: payload),
              let dict = object as? [String: Any] else { return nil }
        if let hello = dict["hello"] {
            guard (hello as? String) == "mobideck",
                  let number = dict["v"] as? NSNumber,
                  CFGetTypeID(number) == CFNumberGetTypeID(),
                  number.doubleValue == number.doubleValue.rounded() else { return nil }
            return .hello(version: number.intValue)
        }
        if dict.keys.contains("source") {
            switch dict["source"] {
            case is NSNull: return .source(nil)
            case let name as String: return .source(name)
            default: return nil
            }
        }
        return .unknown
    }
}

/// The 0x10 demand message the extension sends to the companion.
struct DemandMessage: Equatable, Codable {
    var want: Bool
    var width: Int
    var height: Int
    var fps: Int

    func encodedPayload() -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        // Encoding four scalars cannot fail.
        return (try? encoder.encode(self)) ?? Data("{}".utf8)
    }

    func wireData() -> Data {
        WireFrameParser.encode(type: WireType.demand, payload: encodedPayload())
    }
}
