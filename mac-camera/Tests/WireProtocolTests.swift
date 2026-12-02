import XCTest

final class WireProtocolTests: XCTestCase {

    func testEncodeProducesTypeAndBigEndianLength() {
        let data = WireFrameParser.encode(type: 0x02, payload: Data([0xAA, 0xBB, 0xCC]))
        XCTAssertEqual([UInt8](data), [0x02, 0x00, 0x00, 0x00, 0x03, 0xAA, 0xBB, 0xCC])
    }

    func testRoundTripSeveralMessagesInOneChunk() throws {
        var chunk = WireFrameParser.encode(type: WireType.control, payload: Data("{\"hello\":\"mobideck\",\"v\":1}".utf8))
        chunk.append(WireFrameParser.encode(type: WireType.jpegFrame, payload: Data(repeating: 7, count: 1000)))
        chunk.append(WireFrameParser.encode(type: WireType.jpegFrame, payload: Data()))
        var parser = WireFrameParser()
        let messages = try parser.append(chunk)
        XCTAssertEqual(messages.map(\.type), [0x02, 0x01, 0x01])
        XCTAssertEqual(messages[1].payload, Data(repeating: 7, count: 1000))
        XCTAssertEqual(messages[2].payload, Data())
        XCTAssertEqual(parser.bufferedByteCount, 0)
    }

    func testByteByByteDeliveryReassembles() throws {
        let payload = Data((0..<300).map { UInt8($0 % 251) })
        let encoded = WireFrameParser.encode(type: WireType.jpegFrame, payload: payload)
        var parser = WireFrameParser()
        var received: [WireMessage] = []
        for byte in encoded {
            received += try parser.append(Data([byte]))
        }
        XCTAssertEqual(received, [WireMessage(type: WireType.jpegFrame, payload: payload)])
    }

    func testPartialHeaderAndPayloadAreBuffered() throws {
        let encoded = WireFrameParser.encode(type: WireType.jpegFrame, payload: Data(repeating: 1, count: 10))
        var parser = WireFrameParser()
        XCTAssertEqual(try parser.append(encoded.prefix(3)), [])
        XCTAssertEqual(try parser.append(encoded.dropFirst(3).prefix(5)), [])
        XCTAssertEqual(parser.bufferedByteCount, 8)
        XCTAssertEqual(try parser.append(encoded.dropFirst(8)).count, 1)
        XCTAssertEqual(parser.bufferedByteCount, 0)
    }

    func testPayloadAtLimitIsAccepted() throws {
        let payload = Data(count: WireFrameParser.maxPayload)
        var parser = WireFrameParser()
        let messages = try parser.append(WireFrameParser.encode(type: WireType.jpegFrame, payload: payload))
        XCTAssertEqual(messages.first?.payload.count, WireFrameParser.maxPayload)
    }

    func testOversizedLengthIsRejectedFromHeaderAlone() {
        let length = UInt32(WireFrameParser.maxPayload + 1)
        let header = Data([0x01, UInt8(length >> 24), UInt8((length >> 16) & 0xFF), UInt8((length >> 8) & 0xFF), UInt8(length & 0xFF)])
        var parser = WireFrameParser()
        XCTAssertThrowsError(try parser.append(header)) { error in
            XCTAssertEqual(error as? WireError, .payloadTooLarge(length))
        }
        // A failed parser stays failed: the connection must be closed, never resynchronised.
        XCTAssertThrowsError(try parser.append(WireFrameParser.encode(type: 0x02, payload: Data("{}".utf8))))
    }

    func testHugeLengthIsRejected() {
        var parser = WireFrameParser()
        XCTAssertThrowsError(try parser.append(Data([0x01, 0xFF, 0xFF, 0xFF, 0xFF])))
    }

    // MARK: Control messages

    func testHelloDecodes() {
        XCTAssertEqual(ControlMessage.decode(Data("{\"hello\":\"mobideck\",\"v\":1}".utf8)), .hello(version: 1))
        XCTAssertEqual(ControlMessage.decode(Data("{\"v\":2,\"hello\":\"mobideck\"}".utf8)), .hello(version: 2))
    }

    func testMalformedHellosAreRejected() {
        for json in ["{\"hello\":\"other\",\"v\":1}", "{\"hello\":\"mobideck\"}", "{\"hello\":\"mobideck\",\"v\":true}",
                     "{\"hello\":\"mobideck\",\"v\":\"1\"}", "{\"hello\":\"mobideck\",\"v\":1.5}", "{\"hello\":1,\"v\":1}"] {
            XCTAssertNil(ControlMessage.decode(Data(json.utf8)), json)
        }
    }

    func testSourceDecodes() {
        XCTAssertEqual(ControlMessage.decode(Data("{\"source\":\"Pixel 9\"}".utf8)), .source("Pixel 9"))
        XCTAssertEqual(ControlMessage.decode(Data("{\"source\":null}".utf8)), .source(nil))
        XCTAssertNil(ControlMessage.decode(Data("{\"source\":42}".utf8)))
    }

    func testNonObjectJSONIsMalformed() {
        XCTAssertNil(ControlMessage.decode(Data("[1,2]".utf8)))
        XCTAssertNil(ControlMessage.decode(Data("not json".utf8)))
        XCTAssertNil(ControlMessage.decode(Data()))
        XCTAssertEqual(ControlMessage.decode(Data("{\"future\":true}".utf8)), .unknown)
    }

    func testDemandMessageWireFormat() throws {
        let data = DemandMessage(want: true, width: 1280, height: 720, fps: 30).wireData()
        var parser = WireFrameParser()
        let message = try XCTUnwrap(parser.append(data).first)
        XCTAssertEqual(message.type, 0x10)
        XCTAssertEqual(String(data: message.payload, encoding: .utf8), "{\"fps\":30,\"height\":720,\"want\":true,\"width\":1280}")
    }
}
