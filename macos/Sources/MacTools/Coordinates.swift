import AgentCore
import CoreGraphics
import Foundation

public struct ScreenInfo: Equatable, Sendable {
    public let displayID: UInt32
    /// CoreGraphics global frame: top-left origin, y down.
    public let cgFrame: DesktopRect
    /// AppKit global frame: bottom-left origin, y up (as in NSScreen.frame).
    public let appKitFrame: DesktopRect

    public init(displayID: UInt32, cgFrame: DesktopRect, appKitFrame: DesktopRect) {
        self.displayID = displayID
        self.cgFrame = cgFrame
        self.appKitFrame = appKitFrame
    }
}

public enum CoordinateError: Error, Equatable, CustomStringConvertible {
    case invalidScreenshotSize
    case invalidWindowBounds
    case outsideScreenshot
    case displayNotFound

    public var description: String {
        switch self {
        case .invalidScreenshotSize: return "Screenshot size must be positive."
        case .invalidWindowBounds: return "Window bounds must be non-empty."
        case .outsideScreenshot: return "Point is outside the screenshot."
        case .displayNotFound: return "No screen contains the target rect."
        }
    }
}

public enum ScreenCoordinates {
    /// Convert a point in screenshot pixels to global desktop points.
    /// Handles Retina scale (pixels vs points), negative display origins and display rotation.
    public static func pixelToDesktop(
        pixel: DesktopPoint,
        screenshotSize: DesktopSize,
        windowBounds: DesktopRect,
        display: DisplayTransform
    ) throws -> DesktopPoint {
        guard screenshotSize.width > 0, screenshotSize.height > 0 else {
            throw CoordinateError.invalidScreenshotSize
        }
        guard !windowBounds.isEmpty else {
            throw CoordinateError.invalidWindowBounds
        }
        guard pixel.x >= 0, pixel.y >= 0, pixel.x <= screenshotSize.width, pixel.y <= screenshotSize.height else {
            throw CoordinateError.outsideScreenshot
        }
        let nx = pixel.x / screenshotSize.width
        let ny = pixel.y / screenshotSize.height
        let rotated = rotatedNormalized(nx: nx, ny: ny, quarterTurns: display.rotationQuarterTurns)
        let point = DesktopPoint(
            x: windowBounds.x + rotated.x * windowBounds.width,
            y: windowBounds.y + rotated.y * windowBounds.height
        )
        guard windowBounds.contains(point) else {
            throw CoordinateError.outsideScreenshot
        }
        return point
    }

    public static func desktopToPixel(
        point: DesktopPoint,
        screenshotSize: DesktopSize,
        windowBounds: DesktopRect,
        display: DisplayTransform
    ) throws -> DesktopPoint {
        guard screenshotSize.width > 0, screenshotSize.height > 0 else {
            throw CoordinateError.invalidScreenshotSize
        }
        guard !windowBounds.isEmpty else {
            throw CoordinateError.invalidWindowBounds
        }
        guard windowBounds.contains(point) else {
            throw CoordinateError.outsideScreenshot
        }
        let nx = (point.x - windowBounds.x) / windowBounds.width
        let ny = (point.y - windowBounds.y) / windowBounds.height
        let unrotated = rotatedNormalized(nx: nx, ny: ny, quarterTurns: -display.rotationQuarterTurns)
        return DesktopPoint(
            x: unrotated.x * screenshotSize.width,
            y: unrotated.y * screenshotSize.height
        )
    }

    /// Clockwise quarter turns applied to normalized coordinates.
    public static func rotatedNormalized(nx: Double, ny: Double, quarterTurns: Int) -> (x: Double, y: Double) {
        let turns = ((quarterTurns % 4) + 4) % 4
        switch turns {
        case 1: return (1 - ny, nx)
        case 2: return (1 - nx, 1 - ny)
        case 3: return (ny, 1 - nx)
        default: return (nx, ny)
        }
    }

    /// Convert a CG-global (top-left, y down) rect to AppKit global (bottom-left, y up).
    /// Supports screens with negative origins and external displays.
    public static func appKitRect(fromCGDesktop rect: DesktopRect, screens: [ScreenInfo]) -> CGRect? {
        let center = DesktopPoint(x: rect.midX, y: rect.midY)
        let screen = screens.first { $0.cgFrame.contains(center) }
            ?? screens.first { $0.cgFrame.intersects(rect) }
        guard let screen else { return nil }
        let localX = rect.x - screen.cgFrame.x
        let localYFromTop = rect.y - screen.cgFrame.y
        let originX = screen.appKitFrame.x + localX
        let originY = screen.appKitFrame.y + (screen.cgFrame.height - localYFromTop - rect.height)
        return CGRect(x: originX, y: originY, width: rect.width, height: rect.height)
    }
}
