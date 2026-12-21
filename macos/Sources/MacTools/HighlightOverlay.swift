import AgentCore
import AppKit
import SwiftUI

public struct HighlightGeometry: Equatable, Sendable {
    public let targetRect: DesktopRect
    public let label: String
    public let padding: Double

    public init(targetRect: DesktopRect, label: String, padding: Double = 6) {
        self.targetRect = targetRect
        self.label = label
        self.padding = padding
    }

    public var paddedRect: DesktopRect {
        targetRect.insetBy(dx: padding, dy: padding)
    }
}

public enum HighlightStyle: Equatable, Sendable {
    case outlineOnly
    case full
}

/// Read-only, non-activating, click-through highlight. This controller never posts input events.
@MainActor
public final class HighlightOverlayController {
    private var panels: [NSPanel] = []
    private var dismissWorkItems: [DispatchWorkItem] = []
    private var currentLabels: [String] = []

    public init() {}

    public func show(_ geometry: HighlightGeometry, duration: TimeInterval = 4.0, style: HighlightStyle = .full) {
        dismiss()

        let screens = NSScreen.screens.map { screen -> ScreenInfo in
            let id = (screen.deviceDescription[NSDeviceDescriptionKey("NSScreenNumber")] as? NSNumber)?.uint32Value ?? 0
            let mainHeight = NSScreen.screens.first?.frame.height ?? screen.frame.height
            let cgFrame = DesktopRect(
                x: screen.frame.minX,
                y: mainHeight - screen.frame.maxY,
                width: screen.frame.width,
                height: screen.frame.height
            )
            return ScreenInfo(
                displayID: id,
                cgFrame: cgFrame,
                appKitFrame: DesktopRect(x: screen.frame.minX, y: screen.frame.minY, width: screen.frame.width, height: screen.frame.height)
            )
        }
        guard let appKitRect = ScreenCoordinates.appKitRect(fromCGDesktop: geometry.paddedRect, screens: screens),
              let screen = NSScreen.screens.first(where: { $0.frame.intersects(appKitRect) }) ?? NSScreen.main
        else { return }

        // One transparent overlay window per screen keeps coordinates simple and supports negative origins.
        let panel = ClickThroughPanel(
            contentRect: screen.frame,
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = false
        panel.ignoresMouseEvents = true
        panel.hidesOnDeactivate = false
        panel.level = .floating
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .stationary, .ignoresCycle]
        panel.isReleasedWhenClosed = false

        let localRect = CGRect(
            x: appKitRect.origin.x - screen.frame.origin.x,
            y: appKitRect.origin.y - screen.frame.origin.y,
            width: appKitRect.width,
            height: appKitRect.height
        )
        let view = HighlightView(frame: CGRect(origin: .zero, size: screen.frame.size), targetRect: localRect, label: geometry.label, style: style)
        panel.contentView = view
        panel.orderFrontRegardless()
        panels = [panel]
        currentLabels = [geometry.label]

        let work = DispatchWorkItem { [weak self] in
            Task { @MainActor in self?.dismiss() }
        }
        dismissWorkItems = [work]
        DispatchQueue.main.asyncAfter(deadline: .now() + duration, execute: work)
    }

    public func show(geometries: [HighlightGeometry], duration: TimeInterval = 4.0, style: HighlightStyle = .full) {
        guard let first = geometries.first else { return }
        // Multiple targets on one pass are rare; the first is highlighted and the rest are labelled in the status.
        show(first, duration: duration, style: style)
        currentLabels = geometries.map(\.label)
    }

    public func dismiss() {
        for work in dismissWorkItems { work.cancel() }
        dismissWorkItems.removeAll()
        for panel in panels {
            panel.orderOut(nil)
            panel.contentView = nil
        }
        panels.removeAll()
        currentLabels.removeAll()
    }

    public var isShowing: Bool { !panels.isEmpty }
}

private final class ClickThroughPanel: NSPanel {
    override var canBecomeKey: Bool { false }
    override var canBecomeMain: Bool { false }
}

private final class HighlightView: NSView {
    private let targetRect: CGRect
    private let label: String
    private let style: HighlightStyle

    init(frame: CGRect, targetRect: CGRect, label: String, style: HighlightStyle) {
        self.targetRect = targetRect
        self.label = label
        self.style = style
        super.init(frame: frame)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override var isOpaque: Bool { false }

    override func draw(_ dirtyRect: NSRect) {
        super.draw(dirtyRect)
        guard let context = NSGraphicsContext.current?.cgContext else { return }
        let path = CGPath(roundedRect: targetRect, cornerWidth: 8, cornerHeight: 8, transform: nil)

        if style == .full {
            context.setFillColor(NSColor.controlAccentColor.withAlphaComponent(0.14).cgColor)
            context.addPath(path)
            context.fillPath()
        }
        context.setStrokeColor(NSColor.controlAccentColor.cgColor)
        context.setLineWidth(3)
        context.addPath(path)
        context.strokePath()

        let font = NSFont.systemFont(ofSize: 13, weight: .semibold)
        let attributes: [NSAttributedString.Key: Any] = [
            .font: font,
            .foregroundColor: NSColor.white,
        ]
        let text = NSAttributedString(string: label, attributes: attributes)
        let textSize = text.size()
        let paddingX: CGFloat = 8
        let paddingY: CGFloat = 4
        let pillSize = CGSize(width: textSize.width + paddingX * 2, height: textSize.height + paddingY * 2)
        var pillOrigin = CGPoint(x: targetRect.minX, y: targetRect.maxY + 8)
        if pillOrigin.y + pillSize.height > bounds.maxY {
            pillOrigin.y = max(bounds.minY, targetRect.minY - pillSize.height - 8)
        }
        if pillOrigin.x + pillSize.width > bounds.maxX {
            pillOrigin.x = max(bounds.minX, bounds.maxX - pillSize.width - 4)
        }
        let pillRect = CGRect(origin: pillOrigin, size: pillSize)
        let pillPath = CGPath(roundedRect: pillRect, cornerWidth: 6, cornerHeight: 6, transform: nil)
        context.setFillColor(NSColor.black.withAlphaComponent(0.82).cgColor)
        context.addPath(pillPath)
        context.fillPath()
        text.draw(at: CGPoint(x: pillRect.minX + paddingX, y: pillRect.minY + paddingY))
    }
}
