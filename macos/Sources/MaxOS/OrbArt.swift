import AppKit

/// Draws the Max orb mark from the brand SVG geometry at any size.
enum OrbArt {
    enum Style {
        case glyph
        case glyphTight
        case badge
    }

    static func image(
        pointSize: CGFloat,
        style: Style,
        scale: CGFloat = 2,
        orbitDegrees: CGFloat = 0,
        pulse: CGFloat = 1
    ) -> NSImage {
        let pixels = max(1, Int((pointSize * scale).rounded()))
        guard let cgImage = cgImage(
            pixelSize: pixels,
            style: style,
            orbitDegrees: orbitDegrees,
            pulse: pulse
        ) else {
            return NSImage(size: NSSize(width: pointSize, height: pointSize))
        }
        return NSImage(cgImage: cgImage, size: NSSize(width: pointSize, height: pointSize))
    }

    static func cgImage(
        pixelSize: Int,
        style: Style,
        orbitDegrees: CGFloat = 0,
        pulse: CGFloat = 1
    ) -> CGImage? {
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let context = CGContext(
                  data: nil,
                  width: pixelSize,
                  height: pixelSize,
                  bitsPerComponent: 8,
                  bytesPerRow: 0,
                  space: space,
                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
              )
        else { return nil }
        let rect = CGRect(x: 0, y: 0, width: pixelSize, height: pixelSize)
        context.clear(rect)
        draw(in: context, rect: rect, style: style, orbitDegrees: orbitDegrees, pulse: pulse)
        return context.makeImage()
    }

    static func draw(
        in context: CGContext,
        rect: CGRect,
        style: Style,
        orbitDegrees: CGFloat = 0,
        pulse: CGFloat = 1
    ) {
        guard let space = CGColorSpace(name: CGColorSpace.sRGB) else { return }
        let side = min(rect.width, rect.height)
        guard side > 0 else { return }
        let logical: CGRect
        switch style {
        case .glyph, .badge:
            logical = CGRect(x: 0, y: 0, width: 108, height: 108)
        case .glyphTight:
            logical = CGRect(x: 26.5, y: 26.5, width: 55, height: 55)
        }
        let scale = side / logical.width

        context.saveGState()
        context.translateBy(x: rect.midX - side / 2, y: rect.midY - side / 2)
        context.translateBy(x: 0, y: side)
        context.scaleBy(x: scale, y: -scale)
        context.translateBy(x: -logical.minX, y: -logical.minY)

        if style == .badge {
            drawBadgeBackground(in: context, space: space)
        }
        drawOrb(in: context, space: space, pulse: pulse)
        drawOrbit(in: context, space: space, orbitDegrees: orbitDegrees)

        context.restoreGState()
    }

    private static func drawBadgeBackground(in context: CGContext, space: CGColorSpace) {
        let circle = CGPath(ellipseIn: CGRect(x: 5, y: 5, width: 98, height: 98), transform: nil)
        context.addPath(circle)
        context.setFillColor(color(0x0B0C0E))
        context.fillPath()

        context.saveGState()
        context.addPath(circle)
        context.clip()
        if let glow = CGGradient(
            colorsSpace: space,
            colors: [
                color(0xFF8A3D, alpha: 0.28),
                color(0xE2557A, alpha: 0.08),
                color(0x0B0C0E, alpha: 0)
            ] as CFArray,
            locations: [0, 0.55, 1]
        ) {
            context.drawRadialGradient(
                glow,
                startCenter: CGPoint(x: 54, y: 54),
                startRadius: 0,
                endCenter: CGPoint(x: 54, y: 54),
                endRadius: 46,
                options: []
            )
        }
        context.restoreGState()

        context.addPath(circle)
        context.setStrokeColor(color(0xFFFFFF, alpha: 0.10))
        context.setLineWidth(0.8)
        context.strokePath()
    }

    private static func drawOrb(in context: CGContext, space: CGColorSpace, pulse: CGFloat) {
        context.saveGState()
        context.translateBy(x: 54, y: 54)
        context.scaleBy(x: pulse, y: pulse)
        context.translateBy(x: -54, y: -54)

        let orbPath = CGPath(ellipseIn: CGRect(x: 33, y: 33, width: 42, height: 42), transform: nil)
        context.saveGState()
        context.addPath(orbPath)
        context.clip()
        if let orb = CGGradient(
            colorsSpace: space,
            colors: [
                color(0xFFF1DD),
                color(0xFFC48A),
                color(0xFF8A3D),
                color(0xE2557A),
                color(0x8A3FA0),
                color(0x3A1A55)
            ] as CFArray,
            locations: [0, 0.22, 0.55, 0.8, 0.94, 1]
        ) {
            context.drawRadialGradient(
                orb,
                startCenter: CGPoint(x: 46.5, y: 46),
                startRadius: 0,
                endCenter: CGPoint(x: 54, y: 54),
                endRadius: 21,
                options: []
            )
        }
        if let highlight = CGGradient(
            colorsSpace: space,
            colors: [
                color(0xFFFFFF, alpha: 0.75),
                color(0xFFFFFF, alpha: 0)
            ] as CFArray,
            locations: [0, 1]
        ) {
            context.drawRadialGradient(
                highlight,
                startCenter: CGPoint(x: 47, y: 45.5),
                startRadius: 0,
                endCenter: CGPoint(x: 47, y: 45.5),
                endRadius: 7,
                options: []
            )
        }
        context.restoreGState()
        context.restoreGState()
    }

    private static func drawOrbit(in context: CGContext, space: CGColorSpace, orbitDegrees: CGFloat) {
        context.saveGState()
        context.translateBy(x: 54, y: 54)
        context.rotate(by: orbitDegrees * .pi / 180)
        context.translateBy(x: -54, y: -54)

        let arc = CGMutablePath()
        let steps = 360
        for index in 0...steps {
            let progress = CGFloat(index) / CGFloat(steps)
            let degrees = -25 + 320 * progress
            let radians = degrees * .pi / 180
            let point = CGPoint(
                x: 54 + 26 * cos(radians),
                y: 54 + 26 * sin(radians)
            )
            if index == 0 {
                arc.move(to: point)
            } else {
                arc.addLine(to: point)
            }
        }
        context.addPath(arc)
        context.setLineWidth(2.6)
        context.setLineCap(.round)
        context.setLineJoin(.round)
        context.replacePathWithStrokedPath()
        context.clip()
        if let rim = CGGradient(
            colorsSpace: space,
            colors: [
                color(0xFFC48A),
                color(0xFF8A3D),
                color(0xD9468F),
                color(0x8A3FA0)
            ] as CFArray,
            locations: [0, 0.35, 0.7, 1]
        ) {
            context.drawLinearGradient(
                rim,
                start: CGPoint(x: 28, y: 28),
                end: CGPoint(x: 80, y: 80),
                options: [.drawsBeforeStartLocation, .drawsAfterEndLocation]
            )
        }
        context.restoreGState()

        context.setFillColor(color(0xFF8A3D))
        context.fillEllipse(in: CGRect(x: 72.38 - 2.6, y: 35.62 - 2.6, width: 5.2, height: 5.2))
    }

    private static func color(_ hex: UInt32, alpha: CGFloat = 1) -> CGColor {
        CGColor(
            srgbRed: CGFloat((hex >> 16) & 0xFF) / 255,
            green: CGFloat((hex >> 8) & 0xFF) / 255,
            blue: CGFloat(hex & 0xFF) / 255,
            alpha: alpha
        )
    }
}

enum BrandIcon {
    static let app: NSImage = {
        if let icon = NSImage(named: NSImage.applicationIconName), icon.size.width > 0 {
            return icon
        }
        return OrbArt.image(pointSize: 64, style: .badge, scale: 2)
    }()
}
