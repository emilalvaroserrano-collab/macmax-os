import AgentCore
import AppKit
import ApplicationServices
import Foundation

/// Generational accessibility observer. Observations are scoped to one window and never infer
/// the intended target from the frontmost app alone.
public final class AXDesktopObserver: @unchecked Sendable {
    private let monitor: AXChangeMonitor
    private let lock = NSLock()
    private var generationCount = 0

    public static let maxNodes = 300
    public static let maxDepth = 14

    public init() {
        let monitor = AXChangeMonitor()
        self.monitor = monitor
        monitor.onChange = { [weak self] in
            self?.bumpGeneration()
        }
        monitor.start()
    }

    public var generation: Generation {
        lock.lock()
        defer { lock.unlock() }
        return Generation(generationCount)
    }

    public func bumpGeneration() {
        lock.lock()
        generationCount += 1
        lock.unlock()
    }

    public func observe(_ scope: DesktopScope) async throws -> Observation {
        let currentGeneration = generation
        return try await Task.detached(priority: .userInitiated) { [self] in
            try self.observeSync(scope, generation: currentGeneration)
        }.value
    }

    // MARK: Synchronous implementation

    private func observeSync(_ scope: DesktopScope, generation: Generation) throws -> Observation {
        let observationID = ObservationID("ax-\(UUID().uuidString.prefix(8))")
        let now = ISO8601DateFormatter().string(from: Date())

        switch scope {
        case .entireDesktop:
            let apps = runningApps()
            return Observation(
                id: observationID,
                generation: generation,
                observedAt: now,
                scope: scope,
                focusedWindow: nil,
                window: nil,
                elements: [],
                secure: false,
                truncated: false,
                text: nil,
                screenshot: nil,
                apps: apps
            )
        case .browserTab, .browserContext:
            throw DesktopControllerError.unsupported("Managed browser context observations land with the Playwright bridge (M4).")
        default:
            break
        }

        let target = try resolveTargetWindow(scope)
        let app = target.app
        let windowElement = target.windowElement
        let appElement = target.appElement
        let identity = windowIdentity(for: app, element: windowElement)
        var builder = ElementBuilder(observationID: observationID)
        let elements = builder.collect(root: windowElement, appElement: appElement)

        // Secure fields are marked and their values withheld individually. Whole-window
        // refusal (banking, password managers, health) is an M1 policy check; it must not
        // be approximated by hiding every window that happens to contain a password field.
        return Observation(
            id: observationID,
            generation: generation,
            observedAt: now,
            scope: scope,
            focusedWindow: focusedWindowIdentity(),
            window: identity,
            elements: elements,
            secure: false,
            truncated: builder.truncated,
            text: nil,
            screenshot: nil,
            apps: nil
        )
        .withText()
    }

    private struct TargetWindow {
        let app: NSRunningApplication
        let windowElement: AXUIElement
        let appElement: AXUIElement
    }

    private func resolveTargetWindow(_ scope: DesktopScope) throws -> TargetWindow {
        switch scope {
        case .focusedWindow:
            guard let app = NSWorkspace.shared.frontmostApplication else {
                throw DesktopControllerError.windowNotFound(WindowRef("frontmost"))
            }
            let appElement = AXUIElementCreateApplication(app.processIdentifier)
            if let window = copyElement(appElement, kAXFocusedWindowAttribute) ?? copyElement(appElement, kAXMainWindowAttribute) {
                return TargetWindow(app: app, windowElement: window, appElement: appElement)
            }
            if let windows = copyElements(appElement, kAXWindowsAttribute), let first = windows.first {
                return TargetWindow(app: app, windowElement: first, appElement: appElement)
            }
            throw DesktopControllerError.windowNotFound(WindowRef("focused"))
        case let .application(bundleID):
            guard let app = NSWorkspace.shared.runningApplications.first(where: { $0.bundleIdentifier == bundleID }) else {
                throw DesktopControllerError.windowNotFound(WindowRef(bundleID))
            }
            let appElement = AXUIElementCreateApplication(app.processIdentifier)
            guard let window = copyElement(appElement, kAXFocusedWindowAttribute)
                ?? copyElement(appElement, kAXMainWindowAttribute)
                ?? copyElements(appElement, kAXWindowsAttribute)?.first
            else {
                throw DesktopControllerError.windowNotFound(WindowRef(bundleID))
            }
            return TargetWindow(app: app, windowElement: window, appElement: appElement)
        case let .window(ref):
            let parts = ref.rawValue.split(separator: "|", maxSplits: 2).map(String.init)
            guard parts.count >= 2, let pid = Int32(parts[1]) else {
                throw DesktopControllerError.windowNotFound(ref)
            }
            guard let app = NSWorkspace.shared.runningApplications.first(where: { $0.processIdentifier == pid }) else {
                throw DesktopControllerError.windowNotFound(ref)
            }
            let appElement = AXUIElementCreateApplication(pid)
            let windows = copyElements(appElement, kAXWindowsAttribute) ?? []
            let token = parts.count == 3 ? parts[2] : ""
            for window in windows {
                let candidate = windowIdentity(for: app, element: window)
                if candidate.ref == ref || candidate.token == token {
                    return TargetWindow(app: app, windowElement: window, appElement: appElement)
                }
            }
            throw DesktopControllerError.windowNotFound(ref)
        default:
            throw DesktopControllerError.unsupported("Unsupported observation scope")
        }
    }

    private func focusedWindowIdentity() -> WindowIdentity? {
        guard let app = NSWorkspace.shared.frontmostApplication else { return nil }
        let appElement = AXUIElementCreateApplication(app.processIdentifier)
        guard let window = copyElement(appElement, kAXFocusedWindowAttribute) ?? copyElement(appElement, kAXMainWindowAttribute) else {
            return nil
        }
        return windowIdentity(for: app, element: window)
    }

    private func windowIdentity(for app: NSRunningApplication, element: AXUIElement) -> WindowIdentity {
        let pid = app.processIdentifier
        let bounds = geometry(of: element) ?? DesktopRect(x: 0, y: 0, width: 0, height: 0)
        let title = (copyString(element, kAXTitleAttribute) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let display = displayTransform(for: bounds)
        let token = "\(pid)|\(title)|\(Int(bounds.x))|\(Int(bounds.y))"
        return WindowIdentity(
            ref: WindowRef("win|\(pid)|\(token)"),
            bundleID: app.bundleIdentifier ?? "unknown",
            pid: pid,
            token: token,
            title: title,
            bounds: bounds,
            display: display,
            minimized: copyBool(element, kAXMinimizedAttribute) ?? false,
            documentID: nil,
            browser: nil
        )
    }

    private func displayTransform(for bounds: DesktopRect) -> DisplayTransform {
        let center = DesktopPoint(x: bounds.midX, y: bounds.midY)
        var count: UInt32 = 0
        CGGetActiveDisplayList(0, nil, &count)
        var displays = [CGDirectDisplayID](repeating: 0, count: Int(count))
        CGGetActiveDisplayList(count, &displays, &count)
        let mainHeight = NSScreen.screens.first?.frame.height ?? 0
        for screen in NSScreen.screens {
            let frame = screen.frame
            let cgRect = DesktopRect(
                x: frame.minX,
                y: mainHeight - frame.maxY,
                width: frame.width,
                height: frame.height
            )
            if cgRect.contains(center) {
                let id = (screen.deviceDescription[NSDeviceDescriptionKey("NSScreenNumber")] as? NSNumber)?.uint32Value ?? 0
                return DisplayTransform(
                    displayID: id,
                    originX: cgRect.x,
                    originY: cgRect.y,
                    width: cgRect.width,
                    height: cgRect.height,
                    scale: screen.backingScaleFactor,
                    rotationQuarterTurns: 0
                )
            }
        }
        return DisplayTransform(displayID: CGMainDisplayID(), originX: 0, originY: 0, width: 0, height: 0, scale: 1)
    }

    private func runningApps() -> [AppInfo] {
        let front = NSWorkspace.shared.frontmostApplication?.processIdentifier
        return NSWorkspace.shared.runningApplications
            .filter { $0.activationPolicy == .regular }
            .map { app in
                AppInfo(
                    bundleID: app.bundleIdentifier ?? "unknown",
                    name: app.localizedName ?? app.bundleIdentifier ?? "App",
                    pid: app.processIdentifier,
                    active: app.processIdentifier == front
                )
            }
    }

    // MARK: AX helpers

    private func copyAttribute(_ element: AXUIElement, _ attribute: String) -> CFTypeRef? {
        var value: CFTypeRef?
        let error = AXUIElementCopyAttributeValue(element, attribute as CFString, &value)
        return error == .success ? value : nil
    }

    private func copyElement(_ element: AXUIElement, _ attribute: String) -> AXUIElement? {
        guard let value = copyAttribute(element, attribute) else { return nil }
        guard CFGetTypeID(value) == AXUIElementGetTypeID() else { return nil }
        return unsafeBitCast(value, to: AXUIElement.self)
    }

    private func copyElements(_ element: AXUIElement, _ attribute: String) -> [AXUIElement]? {
        guard let value = copyAttribute(element, attribute) else { return nil }
        guard let array = value as? [AXUIElement] else { return nil }
        return array
    }

    private func copyString(_ element: AXUIElement, _ attribute: String) -> String? {
        guard let value = copyAttribute(element, attribute) else { return nil }
        if let string = value as? String { return string }
        return nil
    }

    private func copyBool(_ element: AXUIElement, _ attribute: String) -> Bool? {
        guard let value = copyAttribute(element, attribute) else { return nil }
        if let number = value as? NSNumber { return number.boolValue }
        return nil
    }

    private func geometry(of element: AXUIElement) -> DesktopRect? {
        guard let positionValue = copyAttribute(element, kAXPositionAttribute),
              let sizeValue = copyAttribute(element, kAXSizeAttribute)
        else { return nil }
        var point = CGPoint.zero
        var size = CGSize.zero
        guard CFGetTypeID(positionValue) == AXValueGetTypeID(),
              CFGetTypeID(sizeValue) == AXValueGetTypeID(),
              AXValueGetValue(positionValue as! AXValue, .cgPoint, &point),
              AXValueGetValue(sizeValue as! AXValue, .cgSize, &size)
        else { return nil }
        return DesktopRect(x: point.x, y: point.y, width: size.width, height: size.height)
    }

    private struct ElementBuilder {
        let observationID: ObservationID
        private var count = 0
        private(set) var truncated = false
        private let observer = AXDesktopObserverSupport()

        init(observationID: ObservationID) {
            self.observationID = observationID
        }

        mutating func collect(root: AXUIElement, appElement: AXUIElement) -> [ObservedElement] {
            var output: [ObservedElement] = []
            traverse(element: root, ancestry: [], depth: 0, output: &output)
            return output
        }

        private mutating func traverse(
            element: AXUIElement,
            ancestry: [AncestryEntry],
            depth: Int,
            output: inout [ObservedElement]
        ) {
            if depth > AXDesktopObserver.maxDepth || count >= AXDesktopObserver.maxNodes {
                if count >= AXDesktopObserver.maxNodes { truncated = true }
                return
            }
            let role = observer.copyString(element, kAXRoleAttribute) ?? "AXUnknown"
            let identifier = observer.copyString(element, kAXIdentifierAttribute)
            let subrole = observer.copyString(element, kAXSubroleAttribute)
            let secure = role == "AXSecureTextField" || subrole == "AXSecureTextField"
            let title = observer.copyString(element, kAXTitleAttribute)
            let description = observer.copyString(element, kAXDescriptionAttribute)
            let help = observer.copyString(element, kAXHelpAttribute)
            var rawValue: String?
            if !secure, let value = observer.copyAttribute(element, kAXValueAttribute) {
                if let string = value as? String {
                    rawValue = string
                } else if let number = value as? NSNumber {
                    rawValue = number.stringValue
                }
            }
            let label = nonEmpty([title, description, help, rawValue].compactMap { $0 }.first)

            let bounds = observer.geometry(element) ?? DesktopRect(x: 0, y: 0, width: 0, height: 0)
            let actions = observer.actionNames(element)
            let isRelevant = nonEmpty(label) != nil || nonEmpty(identifier) != nil || !actions.isEmpty || role == "AXTextField" || role == "AXSecureTextField"
            let isContainer = ["AXWindow", "AXApplication"].contains(role)

            if isRelevant && !isContainer && count < AXDesktopObserver.maxNodes {
                count += 1
                let elementValue = role == "AXStaticText" ? nil : rawValue
                let elementLabel = role == "AXStaticText" ? nonEmpty(rawValue) ?? nonEmpty(label) : nonEmpty(label) ?? nonEmpty(rawValue)
                output.append(ObservedElement(
                    ref: TargetRef("\(observationID.rawValue)#\(count - 1)"),
                    role: role,
                    identifier: nonEmpty(identifier),
                    label: elementLabel,
                    value: secure ? nil : elementValue,
                    enabled: observer.copyBool(element, kAXEnabledAttribute) ?? true,
                    focused: observer.copyBool(element, kAXFocusedAttribute) ?? false,
                    selected: observer.copyBool(element, kAXSelectedAttribute) ?? false,
                    secure: secure,
                    bounds: bounds,
                    actions: actions,
                    ancestry: ancestry
                ))
            }

            if count >= AXDesktopObserver.maxNodes {
                truncated = true
                return
            }
            let nextAncestry = ancestry + [AncestryEntry(role: role, label: nonEmpty(label), identifier: nonEmpty(identifier))]
            guard let children = observer.copyElements(element, kAXChildrenAttribute) else { return }
            for child in children {
                traverse(element: child, ancestry: nextAncestry, depth: depth + 1, output: &output)
                if count >= AXDesktopObserver.maxNodes { break }
            }
        }

        private func nonEmpty(_ value: String?) -> String? {
            guard let trimmed = value?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else { return nil }
            return trimmed
        }
    }
}

/// Thin helpers for reading AX attributes without force casts scattered through the builder.
private final class AXDesktopObserverSupport {
    func copyAttribute(_ element: AXUIElement, _ attribute: String) -> CFTypeRef? {
        var value: CFTypeRef?
        let error = AXUIElementCopyAttributeValue(element, attribute as CFString, &value)
        return error == .success ? value : nil
    }

    func copyString(_ element: AXUIElement, _ attribute: String) -> String? {
        copyAttribute(element, attribute) as? String
    }

    func copyBool(_ element: AXUIElement, _ attribute: String) -> Bool? {
        (copyAttribute(element, attribute) as? NSNumber)?.boolValue
    }

    func copyElements(_ element: AXUIElement, _ attribute: String) -> [AXUIElement]? {
        copyAttribute(element, attribute) as? [AXUIElement]
    }

    func geometry(_ element: AXUIElement) -> DesktopRect? {
        guard let positionValue = copyAttribute(element, kAXPositionAttribute),
              let sizeValue = copyAttribute(element, kAXSizeAttribute),
              CFGetTypeID(positionValue) == AXValueGetTypeID(),
              CFGetTypeID(sizeValue) == AXValueGetTypeID()
        else { return nil }
        var point = CGPoint.zero
        var size = CGSize.zero
        guard AXValueGetValue(positionValue as! AXValue, .cgPoint, &point),
              AXValueGetValue(sizeValue as! AXValue, .cgSize, &size)
        else { return nil }
        return DesktopRect(x: point.x, y: point.y, width: size.width, height: size.height)
    }

    func actionNames(_ element: AXUIElement) -> [String] {
        var names: CFArray?
        guard AXUIElementCopyActionNames(element, &names) == .success, let list = names as? [String] else {
            return []
        }
        return list
    }
}

/// AXObserver + workspace notification bridge that advances the observation generation.
private final class AXChangeMonitor: NSObject, @unchecked Sendable {
    var onChange: (() -> Void)?
    private var observer: AXObserver?
    private var observedPID: pid_t = 0
    private let lock = NSLock()

    override init() {
        super.init()
    }

    func start() {
        let center = NSWorkspace.shared.notificationCenter
        center.addObserver(self, selector: #selector(handleWorkspaceChange), name: NSWorkspace.didActivateApplicationNotification, object: nil)
        center.addObserver(self, selector: #selector(handleWorkspaceChange), name: NSWorkspace.activeSpaceDidChangeNotification, object: nil)
        center.addObserver(self, selector: #selector(handleWorkspaceChange), name: NSWorkspace.didLaunchApplicationNotification, object: nil)
        center.addObserver(self, selector: #selector(handleWorkspaceChange), name: NSWorkspace.didTerminateApplicationNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(handleWorkspaceChange), name: NSApplication.didChangeScreenParametersNotification, object: nil)
        attachToFrontmostApp()
    }

    @objc private func handleWorkspaceChange(_ notification: Notification) {
        if notification.name == NSWorkspace.didActivateApplicationNotification {
            attachToFrontmostApp()
        }
        onChange?()
    }

    private func attachToFrontmostApp() {
        guard let app = NSWorkspace.shared.frontmostApplication else { return }
        let pid = app.processIdentifier
        lock.lock()
        if pid == observedPID, observer != nil {
            lock.unlock()
            return
        }
        observedPID = pid
        lock.unlock()

        var created: AXObserver?
        let callback: AXObserverCallback = { _, _, _, refcon in
            guard let refcon else { return }
            let monitor = Unmanaged<AXChangeMonitor>.fromOpaque(refcon).takeUnretainedValue()
            monitor.onChange?()
        }
        let result = AXObserverCreate(pid, callback, &created)
        guard result == .success, let newObserver = created else { return }
        let appElement = AXUIElementCreateApplication(pid)
        let notifications = [
            kAXFocusedWindowChangedNotification,
            kAXFocusedUIElementChangedNotification,
            kAXWindowMovedNotification,
            kAXWindowResizedNotification,
            kAXValueChangedNotification,
            kAXTitleChangedNotification,
            kAXSelectedChildrenChangedNotification,
            kAXUIElementDestroyedNotification,
        ]
        for name in notifications {
            AXObserverAddNotification(newObserver, appElement, name as CFString, Unmanaged.passUnretained(self).toOpaque())
        }
        let source = AXObserverGetRunLoopSource(newObserver)
        CFRunLoopAddSource(CFRunLoopGetMain(), source, .commonModes)
        lock.lock()
        observer = newObserver
        lock.unlock()
    }
}

/// Read-only desktop controller for the first PR. Observation and resolution work; perform returns
/// blocked so no desktop input can be sent before M2 enables it behind tests.
public final class ReadOnlyMacDesktopController: DesktopController, @unchecked Sendable {
    public let observer: AXDesktopObserver

    public init(observer: AXDesktopObserver = AXDesktopObserver()) {
        self.observer = observer
    }

    public func observe(_ scope: DesktopScope) async throws -> Observation {
        try await observer.observe(scope)
    }

    public func resolve(_ query: TargetQuery, in snapshot: Observation) throws -> TargetRef {
        do {
            return try ElementIndex(snapshot).resolve(query).element.ref
        } catch let error as ElementResolutionError {
            switch error {
            case let .ambiguous(refs): throw DesktopControllerError.ambiguous(refs)
            case .notFound: throw DesktopControllerError.elementNotFound
            case let .staleObservation(expected, received):
                throw DesktopControllerError.staleTarget("observation \(expected.rawValue) expected, got \(received?.rawValue ?? "none")")
            }
        }
    }

    public func perform(_ action: DesktopAction, under lease: InputLease) async -> ToolResult {
        _ = action
        _ = lease
        return .blocked("Desktop input is disabled in this build. Observation and highlighting only.", reason: "input_disabled")
    }

    public func verify(_ expected: Postcondition, after action: ActionID) async -> Evidence {
        let now = ISO8601DateFormatter().string(from: Date())
        switch expected {
        case let .targetVisible(query):
            guard let observation = try? await observe(.focusedWindow),
                  let target = try? ElementIndex(observation).resolve(query)
            else {
                return Evidence(kind: "target_visible", verified: false, summary: "Target is not visible.", checkedAt: now)
            }
            return Evidence(
                kind: "target_visible",
                verified: true,
                summary: "Found \(target.element.displayLabel).",
                actual: .string(target.element.ref.rawValue),
                checkedAt: now
            )
        default:
            return Evidence(kind: "unsupported", verified: false, summary: "Verification is not implemented for this postcondition yet.", checkedAt: now)
        }
    }

    public func stop(_ task: TaskID) async {
        observer.bumpGeneration()
    }
}
