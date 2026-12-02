import CoreVideo
import ImageIO
import UniformTypeIdentifiers
import XCTest

final class FrameRendererTests: XCTestCase {

    func testPoolMakesIOSurfaceBackedBGRABuffers() throws {
        for format in CameraFormat.all {
            let buffer = try XCTUnwrap(PixelBufferFactory(format: format)?.makeBuffer())
            XCTAssertEqual(CVPixelBufferGetWidth(buffer), format.width)
            XCTAssertEqual(CVPixelBufferGetHeight(buffer), format.height)
            XCTAssertEqual(CVPixelBufferGetPixelFormatType(buffer), kCVPixelFormatType_32BGRA)
            XCTAssertNotNil(CVPixelBufferGetIOSurface(buffer))
        }
    }

    func testJPEGIsDecodedAndPillarboxed() throws {
        let jpeg = try XCTUnwrap(TestJPEG.make(width: 640, height: 480, red: 1, green: 0, blue: 0))
        let image = try XCTUnwrap(FrameRenderer.decodeJPEG(jpeg))
        let buffer = try XCTUnwrap(PixelBufferFactory(format: .hd720)?.makeBuffer())
        XCTAssertTrue(FrameRenderer.render(image: image, into: buffer))

        let center = pixel(buffer, x: 640, y: 360)
        XCTAssertGreaterThan(center.r, 200)
        XCTAssertLessThan(center.g, 50)
        // Pillarbox bars (x < 160 and x >= 1120) are black.
        XCTAssertEqual(pixel(buffer, x: 20, y: 360).r, 0)
        XCTAssertEqual(pixel(buffer, x: 1260, y: 100).r, 0)
    }

    func testGarbageIsNotDecoded() {
        XCTAssertNil(FrameRenderer.decodeJPEG(Data("definitely not a jpeg".utf8)))
        XCTAssertNil(FrameRenderer.decodeJPEG(Data()))
    }

    func testPlaceholderHasSlateBackgroundAndText() throws {
        for format in CameraFormat.all {
            let buffer = try XCTUnwrap(PixelBufferFactory(format: format)?.makeBuffer())
            XCTAssertTrue(FrameRenderer.renderPlaceholder(into: buffer))
            let corner = pixel(buffer, x: 2, y: 2)
            XCTAssertEqual(Int(corner.r), 27, accuracy: 2)
            XCTAssertEqual(Int(corner.g), 33, accuracy: 2)
            XCTAssertEqual(Int(corner.b), 41, accuracy: 2)

            // Some bright (text) pixels exist in the middle band; none near the edges.
            var brightInMiddle = 0
            let midY = format.height / 2
            for y in stride(from: midY - format.height / 8, to: midY + format.height / 8, by: 2) {
                for x in stride(from: 0, to: format.width, by: 2) where pixel(buffer, x: x, y: y).r > 150 {
                    brightInMiddle += 1
                }
            }
            XCTAssertGreaterThan(brightInMiddle, 100, "\(format)")
            XCTAssertLessThan(pixel(buffer, x: format.width - 3, y: midY).r, 60)
        }
    }

    private func pixel(_ buffer: CVPixelBuffer, x: Int, y: Int) -> (r: UInt8, g: UInt8, b: UInt8) {
        CVPixelBufferLockBaseAddress(buffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        let base = CVPixelBufferGetBaseAddress(buffer)!.assumingMemoryBound(to: UInt8.self)
        let p = base + y * CVPixelBufferGetBytesPerRow(buffer) + x * 4
        return (p[2], p[1], p[0]) // BGRA
    }
}

enum TestJPEG {
    static func make(width: Int, height: Int, red: CGFloat, green: CGFloat, blue: CGFloat) -> Data? {
        guard let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
                                      space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
        context.setFillColor(CGColor(srgbRed: red, green: green, blue: blue, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        guard let image = context.makeImage() else { return nil }
        let data = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(destination, image, [kCGImageDestinationLossyCompressionQuality: 0.8] as CFDictionary)
        guard CGImageDestinationFinalize(destination) else { return nil }
        return data as Data
    }
}
