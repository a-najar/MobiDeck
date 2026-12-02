import CoreGraphics

/// A video format the camera advertises.
struct CameraFormat: Equatable {
    let width: Int
    let height: Int

    static let hd720 = CameraFormat(width: 1280, height: 720)
    static let hd1080 = CameraFormat(width: 1920, height: 1080)
    static let vga = CameraFormat(width: 640, height: 480)

    /// Index 0 is the default/advertised format.
    static let all: [CameraFormat] = [.hd720, .hd1080, .vga]
    static let frameRate = 30
}

enum FrameGeometry {
    /// Aspect-fit `source` inside `target`, centered, snapped to whole pixels.
    /// The uncovered area is the letterbox (top/bottom) or pillarbox (left/right).
    static func aspectFit(source: CGSize, in target: CGSize) -> CGRect {
        guard source.width > 0, source.height > 0, target.width > 0, target.height > 0 else { return .zero }
        let scale = min(target.width / source.width, target.height / source.height)
        let width = min(target.width, (source.width * scale).rounded())
        let height = min(target.height, (source.height * scale).rounded())
        let x = ((target.width - width) / 2).rounded(.down)
        let y = ((target.height - height) / 2).rounded(.down)
        return CGRect(x: x, y: y, width: width, height: height)
    }
}

/// Where the placeholder's two text lines go. Coordinates are CoreGraphics (origin bottom-left).
struct PlaceholderLayout: Equatable {
    static let title = "MobiDeck Camera"
    static let subtitle = "Open Webcam mode in MobiDeck on your phone"

    /// Text may use at most this fraction of the frame width.
    static let maxTextWidthFraction: CGFloat = 0.86

    let titleFontSize: CGFloat
    let subtitleFontSize: CGFloat
    let titleBaselineY: CGFloat
    let subtitleBaselineY: CGFloat

    init(width: Int, height: Int) {
        let h = CGFloat(height)
        titleFontSize = (h * 0.075).rounded()
        subtitleFontSize = (h * 0.034).rounded()
        let gap = (h * 0.035).rounded()
        // Center the two-line block vertically. Baselines sit at the bottom of each line box.
        let blockHeight = titleFontSize + gap + subtitleFontSize
        let blockBottom = ((h - blockHeight) / 2).rounded()
        subtitleBaselineY = blockBottom
        titleBaselineY = blockBottom + subtitleFontSize + gap
    }

    /// Shrinks `fontSize` proportionally when a line measured at that size is wider than allowed.
    static func fittedFontSize(_ fontSize: CGFloat, measuredWidth: CGFloat, frameWidth: Int) -> CGFloat {
        let maxWidth = CGFloat(frameWidth) * maxTextWidthFraction
        guard measuredWidth > maxWidth, measuredWidth > 0 else { return fontSize }
        return (fontSize * maxWidth / measuredWidth).rounded(.down)
    }

    /// X origin that centers a line of `lineWidth` in the frame.
    static func centeredX(lineWidth: CGFloat, frameWidth: Int) -> CGFloat {
        ((CGFloat(frameWidth) - lineWidth) / 2).rounded()
    }
}
