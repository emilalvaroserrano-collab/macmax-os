import AgentCore
import AppKit
import Combine
import MacTools
import SwiftUI

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    private var model: AppModel!
    private var statusItem: NSStatusItem!
    private var orbPanel: NSPanel!
    private var orbView: OrbView!
    private var mainPanel: NSPanel!
    private var settingsPanel: NSPanel!
    private var phaseSubscription: AnyCancellable?

    func applicationDidFinishLaunching(_ notification: Notification) {
        model = AppModel()
        installStatusItem()
        installOrb()
        installMainPanel()
        installSettingsPanel()
        observePhase()
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        false
    }

    // MARK: Status item

    private func installStatusItem() {
        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        if let button = statusItem.button {
            button.image = NSImage(systemSymbolName: "waveform.circle", accessibilityDescription: "Max")
            button.toolTip = "Max"
        }
        let menu = NSMenu()
        menu.addItem(item("Show Max", #selector(showMainPanel)))
        menu.addItem(.separator())
        menu.addItem(item("Inspect Focused Window", #selector(inspectFocused)))
        menu.addItem(item("Highlight in Finder", #selector(highlightFinder)))
        menu.addItem(.separator())
        menu.addItem(item("Pause", #selector(pauseMax)))
        menu.addItem(item("Take Over", #selector(takeOverMax)))
        menu.addItem(item("Stop", #selector(stopMax), keyEquivalent: "."))
        menu.addItem(.separator())
        menu.addItem(item("Settings…", #selector(showSettings), keyEquivalent: ","))
        menu.addItem(item("Quit Max", #selector(quit), keyEquivalent: "q"))
        statusItem.menu = menu
    }

    private func item(_ title: String, _ action: Selector, keyEquivalent: String = "") -> NSMenuItem {
        let item = NSMenuItem(title: title, action: action, keyEquivalent: keyEquivalent)
        item.target = self
        return item
    }

    // MARK: Orb

    private func installOrb() {
        orbView = OrbView(frame: NSRect(x: 0, y: 0, width: 64, height: 64))
        orbView.onOpen = { [weak self] in self?.showMainPanel() }

        orbPanel = NSPanel(
            contentRect: NSRect(x: 0, y: 0, width: 64, height: 64),
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        orbPanel.isOpaque = false
        orbPanel.backgroundColor = .clear
        orbPanel.hasShadow = false
        orbPanel.level = .floating
        orbPanel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .stationary, .ignoresCycle]
        orbPanel.isReleasedWhenClosed = false
        orbPanel.contentView = orbView
        orbPanel.setFrameOrigin(initialOrbOrigin())
        orbPanel.orderFrontRegardless()
    }

    private func initialOrbOrigin() -> NSPoint {
        let screen = NSScreen.main ?? NSScreen.screens.first
        let frame = screen?.visibleFrame ?? NSRect(x: 0, y: 0, width: 1440, height: 900)
        return NSPoint(x: frame.maxX - 88, y: frame.midY)
    }

    private func observePhase() {
        phaseSubscription = model.$phase
            .receive(on: RunLoop.main)
            .sink { [weak self] phase in
                self?.orbView.phase = phase
            }
    }

    // MARK: Panels

    private func installMainPanel() {
        let size = NSSize(width: 420, height: 560)
        mainPanel = NSPanel(
            contentRect: NSRect(origin: .zero, size: size),
            styleMask: [.titled, .closable, .resizable, .fullSizeContentView],
            backing: .buffered,
            defer: false
        )
        mainPanel.title = "Max"
        mainPanel.titleVisibility = .hidden
        mainPanel.titlebarAppearsTransparent = true
        mainPanel.isFloatingPanel = true
        mainPanel.level = .floating
        mainPanel.hidesOnDeactivate = false
        mainPanel.isReleasedWhenClosed = false
        mainPanel.minSize = NSSize(width: 380, height: 460)
        mainPanel.contentView = NSHostingView(
            rootView: PanelView(model: model, openSettings: { [weak self] in self?.showSettings() })
        )
        mainPanel.center()
    }

    private func installSettingsPanel() {
        let size = NSSize(width: 480, height: 640)
        settingsPanel = NSPanel(
            contentRect: NSRect(origin: .zero, size: size),
            styleMask: [.titled, .closable, .resizable],
            backing: .buffered,
            defer: false
        )
        settingsPanel.title = "Max Settings"
        settingsPanel.isFloatingPanel = true
        settingsPanel.level = .floating
        settingsPanel.hidesOnDeactivate = false
        settingsPanel.isReleasedWhenClosed = false
        settingsPanel.minSize = NSSize(width: 440, height: 520)
        settingsPanel.contentView = NSHostingView(rootView: SettingsView(model: model))
        settingsPanel.center()
    }

    @objc private func showMainPanel() {
        mainPanel.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    @objc private func showSettings() {
        settingsPanel.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    // MARK: Menu actions

    @objc private func inspectFocused() {
        Task { [weak self] in
            guard let self else { return }
            self.showMainPanel()
            let result = await self.model.inspectFocusedWindow()
            self.model.record(result)
        }
    }

    @objc private func highlightFinder() {
        showMainPanel()
        if !model.finderQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            model.highlightFinder()
        } else {
            model.statusText = "Type a Finder item name in the Max panel, then press Highlight in Finder."
        }
    }

    @objc private func pauseMax() {
        model.pause()
    }

    @objc private func takeOverMax() {
        model.takeOver()
    }

    @objc private func stopMax() {
        model.stop()
    }

    @objc private func quit() {
        model.stop()
        NSApp.terminate(nil)
    }
}

/// Lightweight circular orb. Clicking opens the panel; dragging moves the orb.
final class OrbView: NSView {
    var onOpen: (() -> Void)?
    var phase: SessionPhase = .idle {
        didSet { needsDisplay = true }
    }
    private var didDrag = false

    override func draw(_ dirtyRect: NSRect) {
        super.draw(dirtyRect)
        let rect = bounds.insetBy(dx: 5, dy: 5)
        let path = NSBezierPath(ovalIn: rect)
        let accent = color(for: phase)
        NSGradient(starting: accent, ending: NSColor.black.withAlphaComponent(0.82))?
            .draw(in: path, angle: -90)
        NSColor.white.withAlphaComponent(0.28).setStroke()
        path.lineWidth = 1.5
        path.stroke()

        if let symbol = NSImage(systemSymbolName: "waveform", accessibilityDescription: "Max") {
            let configuration = NSImage.SymbolConfiguration(pointSize: 20, weight: .semibold)
                .applying(NSImage.SymbolConfiguration(paletteColors: [.white]))
            let image = symbol.withSymbolConfiguration(configuration) ?? symbol
            let size = image.size
            let origin = NSPoint(
                x: bounds.midX - size.width / 2,
                y: bounds.midY - size.height / 2
            )
            image.draw(at: origin, from: .zero, operation: .sourceOver, fraction: 1)
        }
    }

    private func color(for phase: SessionPhase) -> NSColor {
        switch phase {
        case .idle: return NSColor.systemBlue
        case .listening: return NSColor.systemGreen
        case .working: return NSColor.systemOrange
        case .paused: return NSColor.systemGray
        case .takenOver: return NSColor.systemRed
        }
    }

    override func mouseDown(with event: NSEvent) {
        didDrag = false
    }

    override func mouseDragged(with event: NSEvent) {
        if !didDrag {
            didDrag = true
            window?.performDrag(with: event)
        }
    }

    override func mouseUp(with event: NSEvent) {
        if !didDrag {
            onOpen?()
        }
    }
}
