import Foundation

/// Deterministic in-memory desktop used by contract tests and dry runs. Mirrors the
/// DesktopController protocol and records every attempted input by window/tab.
public final class FakeDesktop: DesktopController, @unchecked Sendable {
    public struct ElementTemplate: Equatable, Sendable {
        public var role: String
        public var identifier: String?
        public var label: String?
        public var value: String?
        public var enabled: Bool
        public var focused: Bool
        public var secure: Bool
        public var bounds: DesktopRect
        public var actions: [String]
        public var ancestry: [AncestryEntry]

        public init(
            role: String,
            identifier: String? = nil,
            label: String? = nil,
            value: String? = nil,
            enabled: Bool = true,
            focused: Bool = false,
            secure: Bool = false,
            bounds: DesktopRect = DesktopRect(x: 0, y: 0, width: 200, height: 24),
            actions: [String] = [],
            ancestry: [AncestryEntry] = []
        ) {
            self.role = role
            self.identifier = identifier
            self.label = label
            self.value = value
            self.enabled = enabled
            self.focused = focused
            self.secure = secure
            self.bounds = bounds
            self.actions = actions
            self.ancestry = ancestry
        }
    }

    public struct WindowState: Sendable {
        public var identity: WindowIdentity
        public var elements: [ElementTemplate]
        public var text: String
    }

    public struct BrowserTabState: Equatable, Sendable {
        public let ref: TabRef
        public let origin: String
        public let title: String
        public let elements: [ElementTemplate]
        public let text: String

        public init(ref: TabRef, origin: String, title: String, elements: [ElementTemplate], text: String) {
            self.ref = ref
            self.origin = origin
            self.title = title
            self.elements = elements
            self.text = text
        }
    }

    public struct BrowserWindowState: Sendable {
        public var context: BrowserContextID
        public var tabs: [BrowserTabState]
        public var activeTab: TabRef
        public var identity: WindowIdentity
    }

    public private(set) var windows: [WindowRef: WindowState]
    public private(set) var browserWindows: [WindowRef: BrowserWindowState]
    public private(set) var focused: WindowRef?
    public private(set) var generation: Generation
    private var observationCounter = 0
    private var actionCounter = 0
    private let display: DisplayTransform

    public private(set) var keystrokesByWindow: [WindowRef: [String]] = [:]
    public private(set) var clicksByWindow: [WindowRef: [String]] = [:]
    public private(set) var keystrokesByTab: [TabRef: [String]] = [:]
    public private(set) var clicksByTab: [TabRef: [String]] = [:]
    public private(set) var hoveredByWindow: [WindowRef: [String]] = [:]
    public private(set) var performedActions: [DesktopAction] = []
    public private(set) var stoppedTasks: Set<TaskID> = []
    public private(set) var files: [String: String] = [:]
    public private(set) var revealRequests: [String] = []

    public init(display: DisplayTransform = DisplayTransform(
        displayID: 1,
        originX: 0,
        originY: 0,
        width: 1512,
        height: 982,
        scale: 2
    )) {
        self.display = display
        self.windows = [:]
        self.browserWindows = [:]
        self.focused = nil
        self.generation = Generation(0)
    }

    // MARK: Builders

    public func addWindow(
        ref: WindowRef,
        bundleID: String,
        pid: Int32,
        title: String,
        bounds: DesktopRect = DesktopRect(x: 100, y: 100, width: 700, height: 500),
        documentID: DocumentID? = nil,
        elements: [ElementTemplate],
        text: String = ""
    ) {
        let token = "\(bundleID):\(pid):\(ref.rawValue)"
        let identity = WindowIdentity(
            ref: ref,
            bundleID: bundleID,
            pid: pid,
            token: token,
            title: title,
            bounds: bounds,
            display: display,
            documentID: documentID
        )
        windows[ref] = WindowState(identity: identity, elements: elements, text: text)
        if focused == nil { focused = ref }
    }

    public func addBrowserWindow(
        ref: WindowRef,
        bundleID: String,
        pid: Int32,
        context: BrowserContextID,
        tabs: [BrowserTabState],
        activeTab: TabRef,
        bounds: DesktopRect = DesktopRect(x: 100, y: 100, width: 1100, height: 700)
    ) {
        guard let firstTab = tabs.first(where: { $0.ref == activeTab }) ?? tabs.first else { return }
        let identity = WindowIdentity(
            ref: ref,
            bundleID: bundleID,
            pid: pid,
            token: "\(bundleID):\(pid):\(ref.rawValue)",
            title: firstTab.title,
            bounds: bounds,
            display: display,
            browser: BrowserIdentity(context: context, tab: firstTab.ref, origin: firstTab.origin)
        )
        browserWindows[ref] = BrowserWindowState(context: context, tabs: tabs, activeTab: firstTab.ref, identity: identity)
        if focused == nil { focused = ref }
    }

    public func userFocus(_ ref: WindowRef) {
        guard windows[ref] != nil || browserWindows[ref] != nil else { return }
        focused = ref
        bumpGeneration()
    }

    public func userSelectTab(context: BrowserContextID, tab: TabRef) {
        for (ref, var state) in browserWindows where state.context == context {
            guard let selected = state.tabs.first(where: { $0.ref == tab }) else { continue }
            state.activeTab = tab
            state.identity = updatedIdentity(state.identity, tab: selected)
            browserWindows[ref] = state
            bumpGeneration()
            return
        }
    }

    public func userEditWindow(_ ref: WindowRef, text: String, title: String? = nil) {
        if var state = windows[ref] {
            state.text = text
            if let title { state.identity = copyIdentity(state.identity, title: title) }
            windows[ref] = state
            bumpGeneration()
        }
    }

    public func userMoveWindow(_ ref: WindowRef, bounds: DesktopRect) {
        if var state = windows[ref] {
            state.identity = copyIdentity(state.identity, bounds: bounds)
            windows[ref] = state
            bumpGeneration()
        }
    }

    public func seedFile(path: String, contents: String) {
        files[path] = contents
    }

    private func bumpGeneration() {
        generation = generation.next()
    }

    private func copyIdentity(
        _ identity: WindowIdentity,
        title: String? = nil,
        bounds: DesktopRect? = nil
    ) -> WindowIdentity {
        WindowIdentity(
            ref: identity.ref,
            bundleID: identity.bundleID,
            pid: identity.pid,
            token: identity.token,
            title: title ?? identity.title,
            bounds: bounds ?? identity.bounds,
            display: identity.display,
            minimized: identity.minimized,
            documentID: identity.documentID,
            browser: identity.browser
        )
    }

    private func updatedIdentity(_ identity: WindowIdentity, tab: BrowserTabState) -> WindowIdentity {
        WindowIdentity(
            ref: identity.ref,
            bundleID: identity.bundleID,
            pid: identity.pid,
            token: identity.token,
            title: tab.title,
            bounds: identity.bounds,
            display: identity.display,
            minimized: identity.minimized,
            documentID: identity.documentID,
            browser: BrowserIdentity(context: identity.browser?.context ?? BrowserContextID(""), tab: tab.ref, frame: nil, origin: tab.origin)
        )
    }

    // MARK: DesktopController

    public func observe(_ scope: DesktopScope) async throws -> Observation {
        observationCounter += 1
        let observationID = ObservationID("obs-\(observationCounter)")
        let focusedIdentity = focused.flatMap { identity(for: $0) }

        var targetWindow: WindowIdentity?
        var elements: [ElementTemplate] = []
        var secure = false

        switch scope {
        case .focusedWindow:
            if let focused {
                targetWindow = focusedIdentity
                elements = elementTemplates(for: focused)
                secure = isSecureWindow(focused)
            }
        case let .window(ref):
            targetWindow = identity(for: ref)
            elements = elementTemplates(for: ref)
            secure = isSecureWindow(ref)
        case let .application(bundleID):
            if let focused, identity(for: focused)?.bundleID == bundleID {
                targetWindow = focusedIdentity
                elements = elementTemplates(for: focused)
                secure = isSecureWindow(focused)
            } else if let match = allWindowRefs().first(where: { identity(for: $0)?.bundleID == bundleID }) {
                targetWindow = identity(for: match)
                elements = elementTemplates(for: match)
                secure = isSecureWindow(match)
            }
        case let .browserTab(context, tab):
            if let found = browserWindows.first(where: { $0.value.context == context && $0.value.tabs.contains(where: { $0.ref == tab }) }) {
                let state = found.value
                if let tabState = state.tabs.first(where: { $0.ref == tab }) {
                    targetWindow = updatedIdentity(state.identity, tab: tabState)
                    elements = tabState.elements
                }
            }
        case let .browserContext(context):
            if let found = browserWindows.first(where: { $0.value.context == context }) {
                targetWindow = found.value.identity
                elements = elementTemplates(for: found.key)
            }
        case .entireDesktop:
            targetWindow = focusedIdentity
            elements = elementTemplates(for: focused)
            secure = focused.map(isSecureWindow) ?? false
        }

        guard let window = targetWindow else {
            throw DesktopControllerError.windowNotFound(WindowRef(focused?.rawValue ?? "none"))
        }

        let minted = elements.enumerated().map { index, template in
            ObservedElement(
                ref: TargetRef("\(observationID.rawValue)#\(index)"),
                role: template.role,
                identifier: template.identifier,
                label: template.label,
                value: template.value,
                enabled: template.enabled,
                focused: template.focused,
                selected: false,
                secure: template.secure,
                bounds: template.bounds,
                actions: template.actions,
                ancestry: template.ancestry
            )
        }

        return Observation(
            id: observationID,
            generation: generation,
            observedAt: ISO8601DateFormatter().string(from: Date()),
            scope: scope,
            focusedWindow: focusedIdentity,
            window: window,
            elements: minted,
            secure: secure,
            truncated: false,
            text: compactText(window: window, elements: minted),
            screenshot: nil,
            apps: nil
        )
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
        actionCounter += 1
        if stoppedTasks.contains(lease.taskID) {
            return .cancelled("Stopped before dispatch.")
        }
        let precheck = liveValidation(lease)
        if let invalidation = precheck {
            return .failed(
                invalidation.message,
                reason: "stale_target",
                data: .object(["lease_reason": .string(invalidation.reason.rawValue)])
            )
        }
        performedActions.append(action)

        switch action {
        case let .typeText(target, text, _, _):
            if let target {
                guard targetAllowed(target, lease: lease) else {
                    return .failed("Target changed or ambiguous.", reason: "stale_target")
                }
            }
            if let tab = currentBrowserTab(lease.windowRef) {
                keystrokesByTab[tab.ref, default: []].append(text)
            }
            keystrokesByWindow[lease.windowRef, default: []].append(text)
            if var state = windows[lease.windowRef] {
                state.text += text
                windows[lease.windowRef] = state
            }
            return .done("Typed into \(lease.windowRef.rawValue).", screenAfter: screenAfter(for: lease.windowRef))
        case let .click(target, _, count):
            guard targetAllowed(target, lease: lease) else {
                return .failed("Target changed or ambiguous.", reason: "stale_target")
            }
            let label = elementLabel(target, in: lease)
            if let tab = currentBrowserTab(lease.windowRef) {
                clicksByTab[tab.ref, default: []].append("\(label)x\(count)")
            }
            clicksByWindow[lease.windowRef, default: []].append("\(label)x\(count)")
            return .done("Clicked \(label).", screenAfter: screenAfter(for: lease.windowRef))
        case let .hover(target):
            guard targetAllowed(target, lease: lease) else {
                return .failed("Target changed or ambiguous.", reason: "stale_target")
            }
            let label = elementLabel(target, in: lease)
            hoveredByWindow[lease.windowRef, default: []].append(label)
            return .done("Hovered \(label).", screenAfter: screenAfter(for: lease.windowRef))
        case let .focusWindow(window):
            guard windows[window] != nil || browserWindows[window] != nil else {
                return .failed("Window not found.", reason: "not_found")
            }
            focused = window
            bumpGeneration()
            return .done("Focused \(window.rawValue).", screenAfter: screenAfter(for: window))
        case let .selectTab(context, tab):
            guard let found = browserWindows.first(where: { $0.value.context == context && $0.value.tabs.contains(where: { $0.ref == tab }) }) else {
                return .failed("Tab not found.", reason: "not_found")
            }
            userSelectTab(context: context, tab: tab)
            return .done("Selected tab \(tab.rawValue).", screenAfter: screenAfter(for: found.key))
        case let .annotate(target, hint):
            guard targetAllowed(target, lease: lease) else {
                return .failed("Target changed or ambiguous.", reason: "stale_target")
            }
            return .done("Highlighted \(elementLabel(target, in: lease)): \(hint).")
        case let .revealFile(path):
            guard files[path] != nil else {
                return .failed("File not found.", reason: "not_found")
            }
            revealRequests.append(path)
            return .done("Revealed \(path).")
        case let .arrangeWindow(window, bounds):
            guard var state = windows[window] else {
                return .failed("Window not found.", reason: "not_found")
            }
            state.identity = copyIdentity(state.identity, bounds: bounds)
            windows[window] = state
            bumpGeneration()
            return .done("Arranged \(window.rawValue).")
        case let .saveAs(document, folder, name):
            let path = folder.hasSuffix("/") ? folder + name : folder + "/" + name
            if files[path] != nil {
                return .failed("A file named \(name) already exists.", reason: "collision")
            }
            let contents = windows[document]?.text ?? ""
            files[path] = contents
            bumpGeneration()
            return .done("Saved \(path).", data: .object(["path": .string(path), "exists": true]))
        case .drag, .pressKey, .shortcut, .selectMenu, .inspectSelection, .scroll, .inspectDownload, .findFiles, .openFile:
            return .blocked("This action is not enabled in the fake desktop.", reason: "not_implemented")
        }
    }

    public func verify(_ expected: Postcondition, after action: ActionID) async -> Evidence {
        let now = ISO8601DateFormatter().string(from: Date())
        switch expected {
        case let .fileContentsEqual(path, digest):
            let actual = files[path]
            let matched = actual != nil && actual == digest
            return Evidence(
                kind: "file_contents",
                verified: matched,
                summary: matched ? "File matches expected contents." : "File missing or differs.",
                expected: .string(digest),
                actual: actual.map(JSONValue.string),
                checkedAt: now
            )
        case let .targetVisible(query):
            guard let observation = try? await observe(.focusedWindow),
                  let resolved = try? ElementIndex(observation).resolve(query)
            else {
                return Evidence(kind: "target_visible", verified: false, summary: "Target not visible.", checkedAt: now)
            }
            return Evidence(
                kind: "target_visible",
                verified: true,
                summary: "Found \(resolved.element.displayLabel).",
                actual: .string(resolved.element.ref.rawValue),
                checkedAt: now
            )
        case let .focusChanged(ref):
            let matched = focused == ref
            return Evidence(
                kind: "focus_changed",
                verified: matched,
                summary: matched ? "Window focused." : "Focus is elsewhere.",
                expected: .string(ref.rawValue),
                actual: focused.map { .string($0.rawValue) },
                checkedAt: now
            )
        case let .windowTitle(ref, title):
            let matched = (windows[ref]?.identity.title ?? browserWindows[ref]?.identity.title) == title
            return Evidence(kind: "window_title", verified: matched, summary: matched ? "Title matches." : "Title differs.", expected: .string(title), actual: .string(windows[ref]?.identity.title ?? ""), checkedAt: now)
        case let .browserOrigin(context, tab, origin):
            let matched = browserWindows.values.contains {
                $0.context == context && $0.activeTab == tab && $0.identity.browser?.origin == origin
            }
            return Evidence(kind: "browser_origin", verified: matched, summary: matched ? "Origin matches." : "Origin differs.", expected: .string(origin), actual: .string(browserWindows.values.first?.identity.browser?.origin ?? ""), checkedAt: now)
        case let .custom(kind, expectedValue):
            return Evidence(kind: kind, verified: false, summary: "Custom postcondition cannot be verified by the fake.", expected: expectedValue, actual: nil, checkedAt: now)
        }
    }

    public func stop(_ task: TaskID) async {
        stoppedTasks.insert(task)
    }

    // MARK: Internals

    private struct Invalidation {
        let reason: LeaseInvalidation
        let message: String
    }

    private func liveValidation(_ lease: InputLease) -> Invalidation? {
        guard focused == lease.windowRef else {
            return Invalidation(reason: .focusChanged, message: "Focus moved to another window.")
        }
        guard lease.generation == generation else {
            return Invalidation(reason: .staleGeneration, message: "The desktop changed after this observation.")
        }
        if lease.invalidated {
            return Invalidation(reason: .invalidated, message: "Lease was invalidated.")
        }
        guard let identity = identity(for: lease.windowRef) else {
            return Invalidation(reason: .windowChanged, message: "The intended window is gone.")
        }
        guard identity.bundleID == lease.bundleID, identity.pid == lease.pid, identity.token == lease.windowToken else {
            return Invalidation(reason: .windowChanged, message: "The intended window changed.")
        }
        guard identity.bounds == lease.windowBounds, identity.display == lease.displayTransform else {
            return Invalidation(reason: .geometryChanged, message: "The window moved, resized or changed display.")
        }
        guard identity.documentID == lease.documentID else {
            return Invalidation(reason: .documentChanged, message: "The document changed.")
        }
        guard identity.browser == lease.browser else {
            return Invalidation(reason: .browserChanged, message: "The browser context or tab changed.")
        }
        if let fingerprint = lease.targetFingerprint {
            let matches = currentElements(for: lease.windowRef).filter { $0.fingerprint == fingerprint && !$0.secure }
            // For browser tabs, compare against the active tab's elements.
            if matches.count != 1 {
                return Invalidation(reason: .targetChanged, message: "The target is missing or no longer unique.")
            }
        }
        return nil
    }

    private func targetAllowed(_ ref: TargetRef, lease: InputLease) -> Bool {
        guard let fingerprint = lease.targetFingerprint else { return false }
        let parts = ref.rawValue.split(separator: "#", maxSplits: 1)
        guard parts.count == 2, let index = Int(parts[1]) else { return false }
        let elements = currentElements(for: lease.windowRef)
        guard elements.indices.contains(index) else { return false }
        return elements[index].fingerprint == fingerprint && !elements[index].secure
    }

    private func elementLabel(_ ref: TargetRef, in lease: InputLease) -> String {
        let parts = ref.rawValue.split(separator: "#", maxSplits: 1)
        guard parts.count == 2, let index = Int(parts[1]) else { return "target" }
        let elements = currentElements(for: lease.windowRef)
        guard elements.indices.contains(index) else { return "target" }
        return elements[index].displayLabel
    }

    private func elementTemplates(for ref: WindowRef?) -> [ElementTemplate] {
        guard let ref else { return [] }
        if let window = windows[ref] { return window.elements }
        guard let browser = browserWindows[ref],
              let tab = browser.tabs.first(where: { $0.ref == browser.activeTab })
        else { return [] }
        return tab.elements
    }

    private func currentElements(for ref: WindowRef) -> [ObservedElement] {
        let templates = elementTemplates(for: ref)
        let observationID = ObservationID("live-\(ref.rawValue)")
        return templates.enumerated().map { index, template in
            ObservedElement(
                ref: TargetRef("\(observationID.rawValue)#\(index)"),
                role: template.role,
                identifier: template.identifier,
                label: template.label,
                value: template.value,
                enabled: template.enabled,
                focused: template.focused,
                selected: false,
                secure: template.secure,
                bounds: template.bounds,
                actions: template.actions,
                ancestry: template.ancestry
            )
        }
    }

    private func currentBrowserTab(_ ref: WindowRef) -> BrowserTabState? {
        guard let browser = browserWindows[ref] else { return nil }
        return browser.tabs.first(where: { $0.ref == browser.activeTab })
    }

    private func identity(for ref: WindowRef?) -> WindowIdentity? {
        guard let ref else { return nil }
        if let state = windows[ref] { return state.identity }
        return browserWindows[ref]?.identity
    }

    private func allWindowRefs() -> [WindowRef] {
        Array(windows.keys) + Array(browserWindows.keys)
    }

    private func isSecureWindow(_ ref: WindowRef) -> Bool {
        windows[ref]?.elements.contains(where: { $0.secure }) ?? false
    }

    private func screenAfter(for ref: WindowRef) -> String {
        let templates = elementTemplates(for: ref)
        let observationID = ObservationID("after-\(ref.rawValue)")
        let minted = templates.enumerated().map { index, template in
            ObservedElement(
                ref: TargetRef("\(observationID.rawValue)#\(index)"),
                role: template.role,
                identifier: template.identifier,
                label: template.label,
                value: template.value,
                enabled: template.enabled,
                focused: template.focused,
                selected: false,
                secure: template.secure,
                bounds: template.bounds,
                actions: template.actions,
                ancestry: template.ancestry
            )
        }
        let windowIdentity = identity(for: ref)
        return Observation(
            id: observationID,
            generation: generation,
            observedAt: ISO8601DateFormatter().string(from: Date()),
            scope: .window(ref),
            focusedWindow: self.focused.flatMap { identity(for: $0) },
            window: windowIdentity,
            elements: minted,
            secure: isSecureWindow(ref),
            truncated: false,
            text: compactText(window: windowIdentity, elements: minted)
        ).compactLines()
    }

    private func compactText(window: WindowIdentity?, elements: [ObservedElement]) -> String {
        Observation(
            id: ObservationID("compact"),
            generation: generation,
            observedAt: "",
            scope: .focusedWindow,
            window: window,
            elements: elements
        ).compactLines()
    }
}
