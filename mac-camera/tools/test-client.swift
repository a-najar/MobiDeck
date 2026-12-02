#!/usr/bin/env swift
// Tiny stand-in for the MobiDeck desktop companion.
//
//   swift tools/test-client.swift --port <port> [--frames 5]
//
// Connects to 127.0.0.1:<port>, performs the hello, announces a source, sends generated
// 1280x720 JPEG frames at ~10 fps, prints every 0x10 "want" message it receives, then
// clears the source and exits. Exit status is non-zero if no want message arrived.
//
// --port is REQUIRED so it is never pointed at a live camera extension by accident;
// the test suite runs it against an in-process server on an ephemeral port.

import CoreGraphics
import Foundation
import ImageIO
import Network
import UniformTypeIdentifiers

func argument(_ name: String) -> String? {
    guard let index = CommandLine.arguments.firstIndex(of: name), index + 1 < CommandLine.arguments.count else { return nil }
    return CommandLine.arguments[index + 1]
}

guard let portText = argument("--port"), let portNumber = UInt16(portText), let port = NWEndpoint.Port(rawValue: portNumber) else {
    FileHandle.standardError.write("usage: swift test-client.swift --port <port> [--frames N]\n".data(using: .utf8)!)
    exit(2)
}
let frameCount = Int(argument("--frames") ?? "5") ?? 5

func frame(_ type: UInt8, _ payload: Data) -> Data {
    var out = Data([type])
    let length = UInt32(payload.count).bigEndian
    withUnsafeBytes(of: length) { out.append(contentsOf: $0) }
    out.append(payload)
    return out
}

func makeJPEG(index: Int) -> Data {
    let width = 1280, height = 720
    let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpace(name: CGColorSpace.sRGB)!,
                            bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    let hue = CGFloat(index % 12) / 12
    context.setFillColor(CGColor(srgbRed: hue, green: 0.4, blue: 1 - hue, alpha: 1))
    context.fill(CGRect(x: 0, y: 0, width: width, height: height))
    context.setFillColor(CGColor(srgbRed: 1, green: 1, blue: 1, alpha: 1))
    context.fill(CGRect(x: 40 + index * 60, y: 300, width: 120, height: 120))
    let data = NSMutableData()
    let destination = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil)!
    CGImageDestinationAddImage(destination, context.makeImage()!, [kCGImageDestinationLossyCompressionQuality: 0.7] as CFDictionary)
    CGImageDestinationFinalize(destination)
    return data as Data
}

let queue = DispatchQueue(label: "client")
let connection = NWConnection(host: "127.0.0.1", port: port, using: .tcp)
let ready = DispatchSemaphore(value: 0)
let lock = NSLock()
var wantMessages = 0
var buffer = Data()

func receive() {
    connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { data, _, isComplete, error in
        if let data { buffer.append(data) }
        while buffer.count >= 5 {
            let bytes = [UInt8](buffer.prefix(5))
            let length = Int(UInt32(bytes[1]) << 24 | UInt32(bytes[2]) << 16 | UInt32(bytes[3]) << 8 | UInt32(bytes[4]))
            guard buffer.count >= 5 + length else { break }
            let payload = buffer.subdata(in: (buffer.startIndex + 5)..<(buffer.startIndex + 5 + length))
            buffer = Data(buffer.dropFirst(5 + length))
            if bytes[0] == 0x10 {
                print("want message: \(String(data: payload, encoding: .utf8) ?? "<binary>")")
                lock.lock(); wantMessages += 1; lock.unlock()
            } else {
                print("unexpected message type 0x\(String(bytes[0], radix: 16))")
            }
        }
        if isComplete || error != nil {
            print("server closed the connection")
            return
        }
        receive()
    }
}

connection.stateUpdateHandler = { state in
    switch state {
    case .ready: ready.signal()
    case .failed(let error):
        print("connection failed: \(error)")
        exit(1)
    default: break
    }
}
connection.start(queue: queue)
guard ready.wait(timeout: .now() + 5) == .success else {
    print("could not connect to 127.0.0.1:\(portNumber)")
    exit(1)
}
print("connected to 127.0.0.1:\(portNumber)")
receive()

func send(_ data: Data) {
    let done = DispatchSemaphore(value: 0)
    connection.send(content: data, completion: .contentProcessed { _ in done.signal() })
    done.wait()
}

send(frame(0x02, Data("{\"hello\":\"mobideck\",\"v\":1}".utf8)))
send(frame(0x02, Data("{\"source\":\"Test Phone\"}".utf8)))
print("hello + source sent")
Thread.sleep(forTimeInterval: 0.5)
for index in 0..<frameCount {
    let jpeg = makeJPEG(index: index)
    send(frame(0x01, jpeg))
    print("sent frame \(index + 1)/\(frameCount) (\(jpeg.count) bytes)")
    Thread.sleep(forTimeInterval: 0.1)
}
send(frame(0x02, Data("{\"source\":null}".utf8)))
Thread.sleep(forTimeInterval: 0.5)
connection.cancel()

lock.lock(); let received = wantMessages; lock.unlock()
print("done: \(received) want message(s) received")
exit(received > 0 ? 0 : 1)
