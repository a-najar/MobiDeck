import XCTest

final class FrameGeometryTests: XCTestCase {

    func testFormatsAdvertise720pFirstAt30fps() {
        XCTAssertEqual(CameraFormat.all, [.hd720, .hd1080, .vga])
        XCTAssertEqual(CameraFormat.all[0], CameraFormat(width: 1280, height: 720))
        XCTAssertEqual(CameraFormat.frameRate, 30)
    }

    func testSameAspectFillsFrame() {
        XCTAssertEqual(FrameGeometry.aspectFit(source: CGSize(width: 1920, height: 1080), in: CGSize(width: 1280, height: 720)),
                       CGRect(x: 0, y: 0, width: 1280, height: 720))
    }

    func testFourByThreeIntoSixteenByNineIsPillarboxed() {
        XCTAssertEqual(FrameGeometry.aspectFit(source: CGSize(width: 640, height: 480), in: CGSize(width: 1280, height: 720)),
                       CGRect(x: 160, y: 0, width: 960, height: 720))
    }

    func testPortraitPhoneFrameIsPillarboxedAndCentered() {
        let rect = FrameGeometry.aspectFit(source: CGSize(width: 720, height: 1280), in: CGSize(width: 1280, height: 720))
        XCTAssertEqual(rect, CGRect(x: 437, y: 0, width: 405, height: 720))
    }

    func testWideFrameIntoFourByThreeIsLetterboxed() {
        XCTAssertEqual(FrameGeometry.aspectFit(source: CGSize(width: 1280, height: 720), in: CGSize(width: 640, height: 480)),
                       CGRect(x: 0, y: 60, width: 640, height: 360))
    }

    func testUpscalesSmallSource() {
        XCTAssertEqual(FrameGeometry.aspectFit(source: CGSize(width: 320, height: 180), in: CGSize(width: 1920, height: 1080)),
                       CGRect(x: 0, y: 0, width: 1920, height: 1080))
    }

    func testFitNeverExceedsTargetAndIsIntegral() {
        for format in CameraFormat.all {
            for (w, h) in [(1, 1), (3, 7), (1079, 1921), (4032, 3024), (333, 1000)] {
                let target = CGSize(width: format.width, height: format.height)
                let rect = FrameGeometry.aspectFit(source: CGSize(width: w, height: h), in: target)
                XCTAssertTrue(CGRect(origin: .zero, size: target).contains(rect), "\(w)x\(h) in \(format)")
                XCTAssertEqual(rect, rect.integral)
                // One dimension always touches the frame edges.
                XCTAssertTrue(rect.width == target.width || rect.height == target.height)
            }
        }
    }

    func testDegenerateSizesYieldZero() {
        XCTAssertEqual(FrameGeometry.aspectFit(source: .zero, in: CGSize(width: 10, height: 10)), .zero)
        XCTAssertEqual(FrameGeometry.aspectFit(source: CGSize(width: 10, height: 10), in: .zero), .zero)
    }

    // MARK: Placeholder

    func testPlaceholderBlockIsVerticallyCentered() {
        for format in CameraFormat.all {
            let layout = PlaceholderLayout(width: format.width, height: format.height)
            XCTAssertGreaterThan(layout.titleBaselineY, layout.subtitleBaselineY, "title sits above subtitle")
            XCTAssertGreaterThan(layout.titleFontSize, layout.subtitleFontSize)
            let top = layout.titleBaselineY + layout.titleFontSize
            let bottom = layout.subtitleBaselineY
            let center = (top + bottom) / 2
            XCTAssertEqual(center, CGFloat(format.height) / 2, accuracy: 1.5, "\(format)")
            XCTAssertGreaterThan(bottom, 0)
            XCTAssertLessThan(top, CGFloat(format.height))
        }
    }

    func testPlaceholderLayoutFor720p() {
        let layout = PlaceholderLayout(width: 1280, height: 720)
        XCTAssertEqual(layout.titleFontSize, 54)
        XCTAssertEqual(layout.subtitleFontSize, 24)
        XCTAssertEqual(layout.subtitleBaselineY, 309)
        XCTAssertEqual(layout.titleBaselineY, 358)
    }

    func testFittedFontSizeShrinksOnlyWhenTooWide() {
        XCTAssertEqual(PlaceholderLayout.fittedFontSize(24, measuredWidth: 500, frameWidth: 1280), 24)
        // 640 * 0.86 = 550.4 allowed; 1100 measured → half size.
        XCTAssertEqual(PlaceholderLayout.fittedFontSize(24, measuredWidth: 1100.8, frameWidth: 640), 12)
    }

    func testCenteredX() {
        XCTAssertEqual(PlaceholderLayout.centeredX(lineWidth: 280, frameWidth: 1280), 500)
        XCTAssertEqual(PlaceholderLayout.centeredX(lineWidth: 0, frameWidth: 640), 320)
    }
}
