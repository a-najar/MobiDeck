import CoreGraphics
import CoreText
import CoreVideo
import Foundation
import ImageIO

/// IOSurface-backed BGRA pixel buffer pool for one ``CameraFormat``.
final class PixelBufferFactory {
    let format: CameraFormat
    private let pool: CVPixelBufferPool
    private let auxAttributes: NSDictionary = [kCVPixelBufferPoolAllocationThresholdKey: 8]

    init?(format: CameraFormat) {
        self.format = format
        let attributes: NSDictionary = [
            kCVPixelBufferWidthKey: format.width,
            kCVPixelBufferHeightKey: format.height,
            kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA,
            kCVPixelBufferIOSurfacePropertiesKey: [:] as NSDictionary,
            kCVPixelBufferCGBitmapContextCompatibilityKey: true,
        ]
        var created: CVPixelBufferPool?
        guard CVPixelBufferPoolCreate(kCFAllocatorDefault, nil, attributes, &created) == kCVReturnSuccess,
              let created else { return nil }
        pool = created
    }

    func makeBuffer() -> CVPixelBuffer? {
        var buffer: CVPixelBuffer?
        let status = CVPixelBufferPoolCreatePixelBufferWithAuxAttributes(kCFAllocatorDefault, pool, auxAttributes, &buffer)
        return status == kCVReturnSuccess ? buffer : nil
    }
}

enum FrameRenderer {
    /// Letterbox colour around phone frames whose aspect differs from the active format.
    static let letterboxColor = CGColor(srgbRed: 0, green: 0, blue: 0, alpha: 1)
    /// Calm dark slate for the placeholder.
    static let placeholderBackground = CGColor(srgbRed: 0.106, green: 0.129, blue: 0.161, alpha: 1)
    static let placeholderTitleColor = CGColor(srgbRed: 0.93, green: 0.95, blue: 0.97, alpha: 1)
    static let placeholderSubtitleColor = CGColor(srgbRed: 0.62, green: 0.67, blue: 0.73, alpha: 1)

    static func decodeJPEG(_ data: Data) -> CGImage? {
        let options: NSDictionary = [kCGImageSourceShouldCache: false, kCGImageSourceTypeIdentifierHint: "public.jpeg"]
        guard let source = CGImageSourceCreateWithData(data as CFData, options),
              CGImageSourceGetCount(source) > 0 else { return nil }
        return CGImageSourceCreateImageAtIndex(source, 0, [kCGImageSourceShouldCacheImmediately: true] as NSDictionary)
    }

    /// Draws `image` aspect-fit into `buffer`, filling the rest with the letterbox colour.
    @discardableResult
    static func render(image: CGImage, into buffer: CVPixelBuffer) -> Bool {
        withContext(buffer) { context, width, height in
            context.setFillColor(letterboxColor)
            context.fill(CGRect(x: 0, y: 0, width: width, height: height))
            context.interpolationQuality = .medium
            let rect = FrameGeometry.aspectFit(
                source: CGSize(width: image.width, height: image.height),
                in: CGSize(width: width, height: height))
            context.draw(image, in: rect)
        }
    }

    /// Renders the "waiting for phone" placeholder into `buffer`.
    @discardableResult
    static func renderPlaceholder(into buffer: CVPixelBuffer) -> Bool {
        withContext(buffer) { context, width, height in
            context.setFillColor(placeholderBackground)
            context.fill(CGRect(x: 0, y: 0, width: width, height: height))
            let layout = PlaceholderLayout(width: width, height: height)
            drawCenteredLine(PlaceholderLayout.title, size: layout.titleFontSize, weight: .semibold,
                             color: placeholderTitleColor, baselineY: layout.titleBaselineY,
                             frameWidth: width, in: context)
            drawCenteredLine(PlaceholderLayout.subtitle, size: layout.subtitleFontSize, weight: .regular,
                             color: placeholderSubtitleColor, baselineY: layout.subtitleBaselineY,
                             frameWidth: width, in: context)
        }
    }

    private enum Weight { case regular, semibold }

    private static func drawCenteredLine(_ text: String, size: CGFloat, weight: Weight, color: CGColor,
                                         baselineY: CGFloat, frameWidth: Int, in context: CGContext) {
        var line = makeLine(text, size: size, weight: weight, color: color)
        let measured = CTLineGetTypographicBounds(line, nil, nil, nil)
        let fitted = PlaceholderLayout.fittedFontSize(size, measuredWidth: CGFloat(measured), frameWidth: frameWidth)
        if fitted != size { line = makeLine(text, size: fitted, weight: weight, color: color) }
        let width = CGFloat(CTLineGetTypographicBounds(line, nil, nil, nil))
        context.textPosition = CGPoint(x: PlaceholderLayout.centeredX(lineWidth: width, frameWidth: frameWidth), y: baselineY)
        CTLineDraw(line, context)
    }

    private static func makeLine(_ text: String, size: CGFloat, weight: Weight, color: CGColor) -> CTLine {
        let base = CTFontCreateUIFontForLanguage(.system, size, nil) ?? CTFontCreateWithName("Helvetica" as CFString, size, nil)
        let font: CTFont
        if weight == .semibold,
           let bold = CTFontCreateCopyWithSymbolicTraits(base, size, nil, .traitBold, .traitBold) {
            font = bold
        } else {
            font = base
        }
        let attributes: [NSAttributedString.Key: Any] = [
            NSAttributedString.Key(kCTFontAttributeName as String): font,
            NSAttributedString.Key(kCTForegroundColorAttributeName as String): color,
        ]
        return CTLineCreateWithAttributedString(NSAttributedString(string: text, attributes: attributes))
    }

    private static func withContext(_ buffer: CVPixelBuffer,
                                    _ draw: (CGContext, Int, Int) -> Void) -> Bool {
        guard CVPixelBufferGetPixelFormatType(buffer) == kCVPixelFormatType_32BGRA else { return false }
        CVPixelBufferLockBaseAddress(buffer, [])
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        let width = CVPixelBufferGetWidth(buffer)
        let height = CVPixelBufferGetHeight(buffer)
        guard let base = CVPixelBufferGetBaseAddress(buffer),
              let space = CGColorSpace(name: CGColorSpace.sRGB),
              let context = CGContext(
                data: base, width: width, height: height, bitsPerComponent: 8,
                bytesPerRow: CVPixelBufferGetBytesPerRow(buffer), space: space,
                bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue)
        else { return false }
        draw(context, width, height)
        context.flush()
        return true
    }
}
