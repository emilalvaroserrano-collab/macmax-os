import Foundation

// MARK: - Geometry

public struct DesktopPoint: Codable, Equatable, Hashable, Sendable {
    public var x: Double
    public var y: Double
    public init(x: Double, y: Double) {
        self.x = x
        self.y = y
    }
}

public struct DesktopSize: Codable, Equatable, Hashable, Sendable {
    public var width: Double
    public var height: Double
    public init(width: Double, height: Double) {
        self.width = width
        self.height = height
    }
}

/// Global desktop points with a top-left origin (CG global coordinate space).
public struct DesktopRect: Codable, Equatable, Hashable, Sendable {
    public var x: Double
    public var y: Double
    public var width: Double
    public var height: Double

    public init(x: Double, y: Double, width: Double, height: Double) {
        self.x = x
        self.y = y
        self.width = width
        self.height = height
    }

    public var maxX: Double { x + width }
    public var maxY: Double { y + height }
    public var midX: Double { x + width / 2 }
    public var midY: Double { y + height / 2 }
    public var isEmpty: Bool { width <= 0 || height <= 0 }

    public func contains(_ point: DesktopPoint) -> Bool {
        point.x >= x && point.x <= maxX && point.y >= y && point.y <= maxY
    }

    public func contains(_ rect: DesktopRect) -> Bool {
        rect.x >= x && rect.y >= y && rect.maxX <= maxX && rect.maxY <= maxY
    }

    public func intersects(_ rect: DesktopRect) -> Bool {
        x < rect.maxX && rect.x < maxX && y < rect.maxY && rect.y < maxY
    }

    public func insetBy(dx: Double, dy: Double) -> DesktopRect {
        DesktopRect(x: x - dx, y: y - dy, width: width + dx * 2, height: height + dy * 2)
    }
}

public struct DisplayTransform: Codable, Equatable, Hashable, Sendable {
    public let displayID: UInt32
    public let originX: Double
    public let originY: Double
    public let width: Double
    public let height: Double
    public let scale: Double
    public let rotationQuarterTurns: Int

    public init(
        displayID: UInt32,
        originX: Double,
        originY: Double,
        width: Double,
        height: Double,
        scale: Double,
        rotationQuarterTurns: Int = 0
    ) {
        self.displayID = displayID
        self.originX = originX
        self.originY = originY
        self.width = width
        self.height = height
        self.scale = scale
        self.rotationQuarterTurns = ((rotationQuarterTurns % 4) + 4) % 4
    }

    public var origin: DesktopPoint { DesktopPoint(x: originX, y: originY) }
    public var frame: DesktopRect { DesktopRect(x: originX, y: originY, width: width, height: height) }
}

// MARK: - Window / browser / document identity

public struct BrowserIdentity: Codable, Equatable, Hashable, Sendable {
    public let context: BrowserContextID
    public let tab: TabRef
    public let frame: FrameRef?
    public let origin: String

    public init(context: BrowserContextID, tab: TabRef, frame: FrameRef? = nil, origin: String) {
        self.context = context
        self.tab = tab
        self.frame = frame
        self.origin = origin
    }
}

public struct WindowIdentity: Codable, Equatable, Hashable, Sendable {
    public let ref: WindowRef
    public let bundleID: String
    public let pid: Int32
    public let token: String
    public let title: String
    public let bounds: DesktopRect
    public let display: DisplayTransform
    public let minimized: Bool
    public let documentID: DocumentID?
    public let browser: BrowserIdentity?

    public init(
        ref: WindowRef,
        bundleID: String,
        pid: Int32,
        token: String,
        title: String,
        bounds: DesktopRect,
        display: DisplayTransform,
        minimized: Bool = false,
        documentID: DocumentID? = nil,
        browser: BrowserIdentity? = nil
    ) {
        self.ref = ref
        self.bundleID = bundleID
        self.pid = pid
        self.token = token
        self.title = title
        self.bounds = bounds
        self.display = display
        self.minimized = minimized
        self.documentID = documentID
        self.browser = browser
    }
}

// MARK: - Scope and observation

public enum DesktopScope: Codable, Equatable, Hashable, Sendable {
    case focusedWindow
    case window(WindowRef)
    case application(bundleID: String)
    case browserTab(context: BrowserContextID, tab: TabRef)
    case browserContext(BrowserContextID)
    case entireDesktop

    enum CodingKeys: String, CodingKey {
        case scope
        case windowRef = "window_ref"
        case bundleID = "bundle_id"
        case context
        case tab
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let scope = try container.decode(String.self, forKey: .scope)
        switch scope {
        case "focused_window":
            self = .focusedWindow
        case "window":
            self = .window(try container.decode(WindowRef.self, forKey: .windowRef))
        case "application":
            self = .application(bundleID: try container.decode(String.self, forKey: .bundleID))
        case "browser_tab":
            self = .browserTab(
                context: try container.decode(BrowserContextID.self, forKey: .context),
                tab: try container.decode(TabRef.self, forKey: .tab)
            )
        case "browser_context":
            self = .browserContext(try container.decode(BrowserContextID.self, forKey: .context))
        case "entire_desktop":
            self = .entireDesktop
        default:
            throw DecodingError.dataCorruptedError(forKey: .scope, in: container, debugDescription: "Unknown scope \(scope)")
        }
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        switch self {
        case .focusedWindow:
            try container.encode("focused_window", forKey: .scope)
        case let .window(ref):
            try container.encode("window", forKey: .scope)
            try container.encode(ref, forKey: .windowRef)
        case let .application(bundleID):
            try container.encode("application", forKey: .scope)
            try container.encode(bundleID, forKey: .bundleID)
        case let .browserTab(context, tab):
            try container.encode("browser_tab", forKey: .scope)
            try container.encode(context, forKey: .context)
            try container.encode(tab, forKey: .tab)
        case let .browserContext(context):
            try container.encode("browser_context", forKey: .scope)
            try container.encode(context, forKey: .context)
        case .entireDesktop:
            try container.encode("entire_desktop", forKey: .scope)
        }
    }
}

public struct AncestryEntry: Codable, Equatable, Hashable, Sendable {
    public let role: String
    public let label: String?
    public let identifier: String?

    public init(role: String, label: String? = nil, identifier: String? = nil) {
        self.role = role
        self.label = label
        self.identifier = identifier
    }
}

public struct ObservedElement: Codable, Equatable, Hashable, Sendable {
    public let ref: TargetRef
    public let role: String
    public let identifier: String?
    public let label: String?
    public let value: String?
    public let enabled: Bool
    public let focused: Bool
    public let selected: Bool
    public let secure: Bool
    public let bounds: DesktopRect
    public let actions: [String]
    public let ancestry: [AncestryEntry]

    public init(
        ref: TargetRef,
        role: String,
        identifier: String? = nil,
        label: String? = nil,
        value: String? = nil,
        enabled: Bool = true,
        focused: Bool = false,
        selected: Bool = false,
        secure: Bool = false,
        bounds: DesktopRect = DesktopRect(x: 0, y: 0, width: 0, height: 0),
        actions: [String] = [],
        ancestry: [AncestryEntry] = []
    ) {
        self.ref = ref
        self.role = role
        self.identifier = identifier
        self.label = label
        self.value = secure ? nil : value
        self.enabled = enabled
        self.focused = focused
        self.selected = selected
        self.secure = secure
        self.bounds = bounds
        self.actions = actions
        self.ancestry = ancestry
    }

    /// Stable identity of the target inside its window. Never includes user content in the value.
    public var fingerprint: String {
        let api = ancestry.map { entry in
            "\(entry.role.lowercased()):\((entry.label ?? "").lowercased()):\((entry.identifier ?? "").lowercased())"
        }.joined(separator: "/")
        return [
            role.lowercased(),
            (identifier ?? "").lowercased(),
            (label ?? "").lowercased(),
            api,
        ].joined(separator: "|")
    }

    public var displayLabel: String {
        label ?? value.map { String($0.prefix(60)) } ?? identifier ?? role
    }
}

public struct ScreenshotInfo: Codable, Equatable, Sendable {
    public let pixelWidth: Int
    public let pixelHeight: Int
    public let windowBounds: DesktopRect
    public let display: DisplayTransform
    public let capturedAt: String

    public init(pixelWidth: Int, pixelHeight: Int, windowBounds: DesktopRect, display: DisplayTransform, capturedAt: String) {
        self.pixelWidth = pixelWidth
        self.pixelHeight = pixelHeight
        self.windowBounds = windowBounds
        self.display = display
        self.capturedAt = capturedAt
    }
}

public struct AppInfo: Codable, Equatable, Sendable {
    public let bundleID: String
    public let name: String
    public let pid: Int32
    public let active: Bool

    public init(bundleID: String, name: String, pid: Int32, active: Bool) {
        self.bundleID = bundleID
        self.name = name
        self.pid = pid
        self.active = active
    }
}

public struct Observation: Codable, Equatable, Sendable {
    public let id: ObservationID
    public let generation: Generation
    public let observedAt: String
    public let scope: DesktopScope
    public let focusedWindow: WindowIdentity?
    public let window: WindowIdentity?
    public let elements: [ObservedElement]
    public let secure: Bool
    public let truncated: Bool
    public let text: String?
    public let screenshot: ScreenshotInfo?
    public let apps: [AppInfo]?

    public init(
        id: ObservationID,
        generation: Generation,
        observedAt: String,
        scope: DesktopScope,
        focusedWindow: WindowIdentity? = nil,
        window: WindowIdentity? = nil,
        elements: [ObservedElement] = [],
        secure: Bool = false,
        truncated: Bool = false,
        text: String? = nil,
        screenshot: ScreenshotInfo? = nil,
        apps: [AppInfo]? = nil
    ) {
        self.id = id
        self.generation = generation
        self.observedAt = observedAt
        self.scope = scope
        self.focusedWindow = focusedWindow
        self.window = window
        self.elements = elements
        self.secure = secure
        self.truncated = truncated
        self.text = text
        self.screenshot = screenshot
        self.apps = apps
    }

    /// Compact text form for tool results. Matches the Android "screen_after" style but scoped to a window.
    public func compactLines(limit: Int = 300) -> String {
        if secure { return "secured" }
        var lines: [String] = []
        if let window {
            lines.append("WINDOW \(window.bundleID) \"\(window.title)\" \(Int(window.bounds.width))x\(Int(window.bounds.height))")
        }
        for element in elements.prefix(limit) {
            var flags: [String] = []
            if !element.enabled { flags.append("disabled") }
            if element.focused { flags.append("foc") }
            if element.selected { flags.append("sel") }
            if element.secure { flags.append("secure") }
            let label = element.label.map { "\"\($0)\"" } ?? ""
            let line = [element.ref.rawValue, element.role, label, flags.joined(separator: " ")]
                .filter { !$0.isEmpty }
                .joined(separator: " ")
            lines.append(line)
        }
        if truncated { lines.append("(truncated)") }
        return lines.joined(separator: "\n")
    }

    /// The same observation with its compact text filled in for tool results.
    public func withText(limit: Int = 300) -> Observation {
        Observation(
            id: id,
            generation: generation,
            observedAt: observedAt,
            scope: scope,
            focusedWindow: focusedWindow,
            window: window,
            elements: elements,
            secure: secure,
            truncated: truncated,
            text: compactLines(limit: limit),
            screenshot: screenshot,
            apps: apps
        )
    }
}

// MARK: - Target queries and resolution

public struct TargetQuery: Codable, Equatable, Sendable {
    public var ref: TargetRef?
    public var role: String?
    public var identifier: String?
    public var label: String?
    public var ancestry: [String]
    public var index: Int?
    public var requireEnabled: Bool
    public var allowSecure: Bool

    public init(
        ref: TargetRef? = nil,
        role: String? = nil,
        identifier: String? = nil,
        label: String? = nil,
        ancestry: [String] = [],
        index: Int? = nil,
        requireEnabled: Bool = true,
        allowSecure: Bool = false
    ) {
        self.ref = ref
        self.role = role
        self.identifier = identifier
        self.label = label
        self.ancestry = ancestry
        self.index = index
        self.requireEnabled = requireEnabled
        self.allowSecure = allowSecure
    }
}

public enum ElementResolutionError: Error, Equatable, Sendable {
    case staleObservation(expected: ObservationID, received: ObservationID?)
    case notFound(TargetQuery)
    case ambiguous([TargetRef])
}

public enum MouseButton: String, Codable, Equatable, Sendable {
    case primary
    case secondary
    case middle
}

public enum ScrollDirection: String, Codable, Equatable, Sendable {
    case up
    case down
    case left
    case right
}

public enum ScrollAmount: String, Codable, Equatable, Sendable {
    case small
    case page
    case toEnd = "to_end"
}

public enum DesktopAction: Codable, Equatable, Sendable {
    case focusWindow(window: WindowRef)
    case arrangeWindow(window: WindowRef, bounds: DesktopRect)
    case click(target: TargetRef, button: MouseButton, count: Int)
    case hover(target: TargetRef)
    case drag(source: TargetRef, destination: TargetRef, durationMs: Int?)
    case typeText(target: TargetRef?, text: String, clearFirst: Bool, submit: Bool)
    case pressKey(target: TargetRef?, key: String)
    case shortcut(window: WindowRef, keys: [String])
    case selectMenu(window: WindowRef, path: [String])
    case inspectSelection(window: WindowRef)
    case scroll(window: WindowRef, direction: ScrollDirection, amount: ScrollAmount, target: TargetRef?)
    case annotate(target: TargetRef, hint: String)
    case selectTab(context: BrowserContextID, tab: TabRef)
    case inspectDownload(download: String)
    case findFiles(root: String, query: String, limit: Int?)
    case openFile(path: String)
    case saveAs(document: WindowRef, folder: String, name: String)
    case revealFile(path: String)
}

public enum Postcondition: Codable, Equatable, Sendable {
    case targetVisible(TargetQuery)
    case focusChanged(WindowRef)
    case windowTitle(WindowRef, String)
    case browserOrigin(BrowserContextID, TabRef, origin: String)
    case fileContentsEqual(path: String, digest: String)
    case custom(kind: String, expected: JSONValue)
}

public struct Evidence: Codable, Equatable, Sendable {
    public let kind: String
    public let verified: Bool
    public let summary: String
    public let expected: JSONValue?
    public let actual: JSONValue?
    public let checkedAt: String

    public init(
        kind: String,
        verified: Bool,
        summary: String,
        expected: JSONValue? = nil,
        actual: JSONValue? = nil,
        checkedAt: String
    ) {
        self.kind = kind
        self.verified = verified
        self.summary = summary
        self.expected = expected
        self.actual = actual
        self.checkedAt = checkedAt
    }
}

// MARK: - Controller protocol and errors

public protocol DesktopController: Sendable {
    func observe(_ scope: DesktopScope) async throws -> Observation
    func resolve(_ query: TargetQuery, in snapshot: Observation) throws -> TargetRef
    func perform(_ action: DesktopAction, under lease: InputLease) async -> ToolResult
    func verify(_ expected: Postcondition, after action: ActionID) async -> Evidence
    func stop(_ task: TaskID) async
}

public enum DesktopControllerError: Error, Equatable, Sendable, CustomStringConvertible {
    case unsupported(String)
    case permissionDenied(String)
    case windowNotFound(WindowRef)
    case elementNotFound
    case ambiguous([TargetRef])
    case staleTarget(String)
    case io(String)

    public var description: String {
        switch self {
        case let .unsupported(message): return "unsupported: \(message)"
        case let .permissionDenied(permission): return "permission denied: \(permission)"
        case let .windowNotFound(ref): return "window not found: \(ref.rawValue)"
        case .elementNotFound: return "element not found"
        case let .ambiguous(refs): return "ambiguous targets: \(refs.map(\.rawValue).joined(separator: ", "))"
        case let .staleTarget(reason): return "stale target: \(reason)"
        case let .io(message): return "io error: \(message)"
        }
    }
}
