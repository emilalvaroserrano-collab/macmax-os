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
            let icon = OrbArt.image(pointSize: 18, style: .glyphTight, scale: 3)
            icon.isTemplate = false
            button.image = icon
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

/// Animated circular Max orb. Clicking opens the panel; dragging moves the orb.
final class OrbView: NSView {
    var onOpen: (() -> Void)?
    var phase: SessionPhase = .idle {
        didSet {
            if phase != oldValue { needsDisplay = true }
        }
    }
    private var didDrag = false
    private var timer: Timer?
    private var lastTick: CFTimeInterval = 0
    private var orbitDegrees: CGFloat = 0
    private var pulseElapsed: CFTimeInterval = 0

    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        if window == nil {
            stopAnimating()
        } else {
            startAnimating()
        }
    }

    deinit {
        timer?.invalidate()
    }

    private func startAnimating() {
        guard timer == nil else { return }
        lastTick = CACurrentMediaTime()
        let timer = Timer(timeInterval: 1.0 / 30.0, repeats: true) { [weak self] _ in
            self?.tick()
        }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }

    private func stopAnimating() {
        timer?.invalidate()
        timer = nil
    }

    private func tick() {
        guard !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion else {
            if orbitDegrees != 0 || pulseElapsed != 0 {
                orbitDegrees = 0
                pulseElapsed = 0
                needsDisplay = true
            }
            return
        }
        let now = CACurrentMediaTime()
        let delta = min(max(now - lastTick, 0), 0.1)
        lastTick = now
        let speed = rotationSpeed
        let amplitude = pulseAmplitude
        guard speed > 0 || amplitude > 0 else { return }
        if speed > 0 {
            orbitDegrees = (orbitDegrees + CGFloat(speed * delta)).truncatingRemainder(dividingBy: 360)
        }
        if amplitude > 0 {
            pulseElapsed += delta
        }
        needsDisplay = true
    }

    private var rotationSpeed: Double {
        switch phase {
        case .idle: return 16
        case .listening: return 46
        case .working: return 92
        case .paused: return 0
        case .takenOver: return 22
        }
    }

    private var pulseAmplitude: CGFloat {
        switch phase {
        case .idle: return 0.022
        case .listening: return 0.04
        case .working: return 0.055
        case .paused: return 0
        case .takenOver: return 0.025
        }
    }

    private var pulsePeriod: Double {
        switch phase {
        case .idle: return 2.8
        case .listening: return 2.0
        case .working: return 1.2
        case .paused: return 2.0
        case .takenOver: return 2.4
        }
    }

    override func draw(_ dirtyRect: NSRect) {
        guard let context = NSGraphicsContext.current?.cgContext else { return }
        let amplitude = NSWorkspace.shared.accessibilityDisplayShouldReduceMotion ? 0 : pulseAmplitude
        let pulse = 1 + amplitude * CGFloat(sin(pulseElapsed * 2 * .pi / pulsePeriod))
        OrbArt.draw(
            in: context,
            rect: bounds,
            style: .badge,
            orbitDegrees: orbitDegrees,
            pulse: pulse
        )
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
