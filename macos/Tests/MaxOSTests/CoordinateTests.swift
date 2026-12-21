import AgentCore
import Foundation
import MacTools

enum CoordinateTests {
    static let window = DesktopRect(x: 100, y: 200, width: 700, height: 500)
    static let screenshot = DesktopSize(width: 1400, height: 1000)
    static let display = DisplayTransform(displayID: 1, originX: 0, originY: 0, width: 1512, height: 982, scale: 2)

    static let tests: [TestDefinition] = [
        TestDefinition(name: "CoordinateTests.retinaPixelToPoint") { recorder in
            // 2x screenshot: 1400x1000 px over a 700x500 pt window.
            let center = try ScreenCoordinates.pixelToDesktop(
                pixel: DesktopPoint(x: 700, y: 500),
                screenshotSize: screenshot,
                windowBounds: window,
                display: display
            )
            recorder.equal(center, DesktopPoint(x: 450, y: 450), "center maps to window center")

            let topLeft = try ScreenCoordinates.pixelToDesktop(
                pixel: DesktopPoint(x: 0, y: 0),
                screenshotSize: screenshot,
                windowBounds: window,
                display: display
            )
            recorder.equal(topLeft, DesktopPoint(x: 100, y: 200), "top-left maps to window origin")

            let bottomRight = try ScreenCoordinates.pixelToDesktop(
                pixel: DesktopPoint(x: 1400, y: 1000),
                screenshotSize: screenshot,
                windowBounds: window,
                display: display
            )
            recorder.equal(bottomRight, DesktopPoint(x: 800, y: 700), "bottom-right maps to window max")
        },

        TestDefinition(name: "CoordinateTests.negativeDisplayOrigin") { recorder in
            let leftWindow = DesktopRect(x: -1800, y: 100, width: 400, height: 300)
            let point = try ScreenCoordinates.pixelToDesktop(
                pixel: DesktopPoint(x: 200, y: 150),
                screenshotSize: DesktopSize(width: 400, height: 300),
                windowBounds: leftWindow,
                display: DisplayTransform(displayID: 2, originX: -1920, originY: 0, width: 1920, height: 1080, scale: 2)
            )
            recorder.equal(point, DesktopPoint(x: -1600, y: 250), "negative-origin windows keep global coordinates")
        },

        TestDefinition(name: "CoordinateTests.rotationRoundTrip") { recorder in
            for turns in 0...3 {
                let rotated = ScreenCoordinates.rotatedNormalized(nx: 0.25, ny: 0.75, quarterTurns: turns)
                let restored = ScreenCoordinates.rotatedNormalized(nx: rotated.x, ny: rotated.y, quarterTurns: -turns)
                recorder.check(abs(restored.x - 0.25) < 1e-9 && abs(restored.y - 0.75) < 1e-9, "quarter turns \(turns) round trip")
            }
            let once = ScreenCoordinates.rotatedNormalized(nx: 0, ny: 0, quarterTurns: 1)
            recorder.equal(once.x, 1, "rotation 1 moves top-left to top-right")
            recorder.equal(once.y, 0, "rotation 1 keeps y")
        },

        TestDefinition(name: "CoordinateTests.pixelPointRoundTrip") { recorder in
            let rotated = DisplayTransform(displayID: 1, originX: 0, originY: 0, width: 1512, height: 982, scale: 2, rotationQuarterTurns: 1)
            let pixel = DesktopPoint(x: 137, y: 44)
            let desktop = try ScreenCoordinates.pixelToDesktop(
                pixel: pixel,
                screenshotSize: screenshot,
                windowBounds: window,
                display: rotated
            )
            let back = try ScreenCoordinates.desktopToPixel(
                point: desktop,
                screenshotSize: screenshot,
                windowBounds: window,
                display: rotated
            )
            recorder.check(abs(back.x - pixel.x) < 1e-9 && abs(back.y - pixel.y) < 1e-9, "rotated round trip returns the pixel")
        },

        TestDefinition(name: "CoordinateTests.invalidInputsThrow") { recorder in
            do {
                _ = try ScreenCoordinates.pixelToDesktop(
                    pixel: DesktopPoint(x: 0, y: 0),
                    screenshotSize: DesktopSize(width: 0, height: 100),
                    windowBounds: window,
                    display: display
                )
                recorder.fail("zero screenshot width must throw")
            } catch let error as CoordinateError {
                recorder.equal(error, .invalidScreenshotSize, "invalid screenshot size")
            }
            do {
                _ = try ScreenCoordinates.pixelToDesktop(
                    pixel: DesktopPoint(x: 0, y: 0),
                    screenshotSize: screenshot,
                    windowBounds: DesktopRect(x: 0, y: 0, width: 0, height: 0),
                    display: display
                )
                recorder.fail("empty window must throw")
            } catch let error as CoordinateError {
                recorder.equal(error, .invalidWindowBounds, "invalid window bounds")
            }
            do {
                _ = try ScreenCoordinates.pixelToDesktop(
                    pixel: DesktopPoint(x: 2000, y: 0),
                    screenshotSize: screenshot,
                    windowBounds: window,
                    display: display
                )
                recorder.fail("out-of-screenshot pixel must throw")
            } catch let error as CoordinateError {
                recorder.equal(error, .outsideScreenshot, "outside screenshot")
            }
        },

        TestDefinition(name: "CoordinateTests.cgToAppKitConversion") { recorder in
            let screens = [
                ScreenInfo(
                    displayID: 1,
                    cgFrame: DesktopRect(x: 0, y: 0, width: 1512, height: 982),
                    appKitFrame: DesktopRect(x: 0, y: 0, width: 1512, height: 982)
                ),
            ]
            let converted = ScreenCoordinates.appKitRect(
                fromCGDesktop: DesktopRect(x: 100, y: 200, width: 50, height: 40),
                screens: screens
            )
            recorder.equal(converted, CGRect(x: 100, y: 742, width: 50, height: 40), "CG top-left flips to AppKit bottom-left")

            let external = [
                ScreenInfo(
                    displayID: 1,
                    cgFrame: DesktopRect(x: 0, y: 0, width: 1512, height: 982),
                    appKitFrame: DesktopRect(x: 0, y: 0, width: 1512, height: 982)
                ),
                ScreenInfo(
                    displayID: 2,
                    cgFrame: DesktopRect(x: -1920, y: 0, width: 1920, height: 1080),
                    appKitFrame: DesktopRect(x: -1920, y: 0, width: 1920, height: 1080)
                ),
            ]
            let left = ScreenCoordinates.appKitRect(
                fromCGDesktop: DesktopRect(x: -1800, y: 100, width: 100, height: 50),
                screens: external
            )
            recorder.equal(left, CGRect(x: -1800, y: 930, width: 100, height: 50), "external display keeps negative origin")

            let missing = ScreenCoordinates.appKitRect(
                fromCGDesktop: DesktopRect(x: 5000, y: 5000, width: 10, height: 10),
                screens: external
            )
            recorder.equal(missing, nil, "rect outside every screen returns nil")
        },
    ]
}
