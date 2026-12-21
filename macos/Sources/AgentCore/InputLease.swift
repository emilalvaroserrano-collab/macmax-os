import Foundation

public struct TaskState: Codable, Equatable, Sendable {
    public let taskID: TaskID
    public var revision: Revision
    public var cancelled: Bool
    public var userTookOver: Bool
    public var paused: Bool

    public init(
        taskID: TaskID,
        revision: Revision = Revision(1),
        cancelled: Bool = false,
        userTookOver: Bool = false,
        paused: Bool = false
    ) {
        self.taskID = taskID
        self.revision = revision
        self.cancelled = cancelled
        self.userTookOver = userTookOver
        self.paused = paused
    }

    /// A correction always starts a new revision and invalidates the old work.
    public func corrected() -> TaskState {
        TaskState(taskID: taskID, revision: revision.next(), cancelled: false, userTookOver: false, paused: false)
    }

    public func cancelling() -> TaskState {
        var copy = self
        copy.cancelled = true
        return copy
    }

    public func takingOver() -> TaskState {
        var copy = self
        copy.userTookOver = true
        return copy
    }
}

public struct InputLease: Codable, Equatable, Sendable {
    public let leaseID: String
    public let taskID: TaskID
    public let revision: Revision
    public let generation: Generation
    public let observationID: ObservationID
    public let bundleID: String
    public let pid: Int32
    public let windowToken: String
    public let windowRef: WindowRef
    public let windowBounds: DesktopRect
    public let displayTransform: DisplayTransform
    public let targetRef: TargetRef?
    public let targetFingerprint: String?
    public let documentID: DocumentID?
    public let browser: BrowserIdentity?
    public let issuedAt: Date
    public var invalidated: Bool

    enum CodingKeys: String, CodingKey {
        case leaseID
        case taskID
        case revision
        case generation
        case observationID
        case bundleID
        case pid
        case windowToken
        case windowRef
        case windowBounds
        case displayTransform
        case targetRef
        case targetFingerprint
        case documentID
        case browser
        case issuedAt
        case invalidated
    }

    /// Leases serialize with ISO-8601 dates so fixtures are readable and stable.
    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        leaseID = try container.decode(String.self, forKey: .leaseID)
        taskID = try container.decode(TaskID.self, forKey: .taskID)
        revision = try container.decode(Revision.self, forKey: .revision)
        generation = try container.decode(Generation.self, forKey: .generation)
        observationID = try container.decode(ObservationID.self, forKey: .observationID)
        bundleID = try container.decode(String.self, forKey: .bundleID)
        pid = try container.decode(Int32.self, forKey: .pid)
        windowToken = try container.decode(String.self, forKey: .windowToken)
        windowRef = try container.decode(WindowRef.self, forKey: .windowRef)
        windowBounds = try container.decode(DesktopRect.self, forKey: .windowBounds)
        displayTransform = try container.decode(DisplayTransform.self, forKey: .displayTransform)
        targetRef = try container.decodeIfPresent(TargetRef.self, forKey: .targetRef)
        targetFingerprint = try container.decodeIfPresent(String.self, forKey: .targetFingerprint)
        documentID = try container.decodeIfPresent(DocumentID.self, forKey: .documentID)
        browser = try container.decodeIfPresent(BrowserIdentity.self, forKey: .browser)
        let issued = try container.decode(String.self, forKey: .issuedAt)
        guard let date = ISO8601DateFormatter().date(from: issued) else {
            throw DecodingError.dataCorruptedError(forKey: .issuedAt, in: container, debugDescription: "Invalid ISO-8601 date")
        }
        issuedAt = date
        invalidated = try container.decodeIfPresent(Bool.self, forKey: .invalidated) ?? false
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(leaseID, forKey: .leaseID)
        try container.encode(taskID, forKey: .taskID)
        try container.encode(revision, forKey: .revision)
        try container.encode(generation, forKey: .generation)
        try container.encode(observationID, forKey: .observationID)
        try container.encode(bundleID, forKey: .bundleID)
        try container.encode(pid, forKey: .pid)
        try container.encode(windowToken, forKey: .windowToken)
        try container.encode(windowRef, forKey: .windowRef)
        try container.encode(windowBounds, forKey: .windowBounds)
        try container.encode(displayTransform, forKey: .displayTransform)
        try container.encodeIfPresent(targetRef, forKey: .targetRef)
        try container.encodeIfPresent(targetFingerprint, forKey: .targetFingerprint)
        try container.encodeIfPresent(documentID, forKey: .documentID)
        try container.encodeIfPresent(browser, forKey: .browser)
        try container.encode(ISO8601DateFormatter().string(from: issuedAt), forKey: .issuedAt)
        try container.encode(invalidated, forKey: .invalidated)
    }

    public init(
        leaseID: String,
        taskID: TaskID,
        revision: Revision,
        generation: Generation,
        observationID: ObservationID,
        bundleID: String,
        pid: Int32,
        windowToken: String,
        windowRef: WindowRef,
        windowBounds: DesktopRect,
        displayTransform: DisplayTransform,
        targetRef: TargetRef? = nil,
        targetFingerprint: String? = nil,
        documentID: DocumentID? = nil,
        browser: BrowserIdentity? = nil,
        issuedAt: Date,
        invalidated: Bool = false
    ) {
        self.leaseID = leaseID
        self.taskID = taskID
        self.revision = revision
        self.generation = generation
        self.observationID = observationID
        self.bundleID = bundleID
        self.pid = pid
        self.windowToken = windowToken
        self.windowRef = windowRef
        self.windowBounds = windowBounds
        self.displayTransform = displayTransform
        self.targetRef = targetRef
        self.targetFingerprint = targetFingerprint
        self.documentID = documentID
        self.browser = browser
        self.issuedAt = issuedAt
        self.invalidated = invalidated
    }

    /// Bind an action to the exact window, document and target of one observation.
    public static func mint(
        leaseID: String = UUID().uuidString,
        task: TaskState,
        observation: Observation,
        target: ObservedElement? = nil,
        now: Date = Date()
    ) throws -> InputLease {
        guard let window = observation.window ?? observation.focusedWindow else {
            throw DesktopControllerError.unsupported("No window identity in observation")
        }
        if let target, target.secure {
            throw DesktopControllerError.permissionDenied("secure field")
        }
        return InputLease(
            leaseID: leaseID,
            taskID: task.taskID,
            revision: task.revision,
            generation: observation.generation,
            observationID: observation.id,
            bundleID: window.bundleID,
            pid: window.pid,
            windowToken: window.token,
            windowRef: window.ref,
            windowBounds: window.bounds,
            displayTransform: window.display,
            targetRef: target?.ref,
            targetFingerprint: target?.fingerprint,
            documentID: window.documentID,
            browser: target == nil ? window.browser : window.browser,
            issuedAt: now
        )
    }
}

public enum LeaseInvalidation: String, Codable, Equatable, Sendable {
    case taskMismatch = "task_mismatch"
    case revisionChanged = "revision_changed"
    case cancelled
    case userTookOver = "user_took_over"
    case paused
    case expired
    case invalidated
    case staleGeneration = "stale_generation"
    case focusChanged = "focus_changed"
    case windowChanged = "window_changed"
    case geometryChanged = "geometry_changed"
    case displayChanged = "display_changed"
    case documentChanged = "document_changed"
    case browserChanged = "browser_changed"
    case targetChanged = "target_changed"
}

public enum LeaseValidation: Equatable, Sendable {
    case valid
    case rejected(reason: LeaseInvalidation, message: String, freshObservationRequired: Bool)

    public var isValid: Bool {
        if case .valid = self { return true }
        return false
    }

    public var reason: LeaseInvalidation? {
        if case let .rejected(reason, _, _) = self { return reason }
        return nil
    }
}

/// Pure lease validation. Re-run after suspension and immediately before every input event.
public enum LeaseValidator {
    public static let defaultMaxAge: TimeInterval = 30

    public static func validate(
        _ lease: InputLease,
        task: TaskState,
        current: Observation,
        now: Date = Date(),
        maxAge: TimeInterval = defaultMaxAge
    ) -> LeaseValidation {
        guard lease.taskID == task.taskID else {
            return reject(.taskMismatch, "Lease belongs to another task.")
        }
        guard lease.revision == task.revision else {
            return reject(.revisionChanged, "Task revision changed; discard stale work.")
        }
        if task.cancelled { return reject(.cancelled, "Task was cancelled.") }
        if task.userTookOver { return reject(.userTookOver, "User took over.") }
        if task.paused { return reject(.paused, "Task is paused.") }
        if lease.invalidated { return reject(.invalidated, "Lease was invalidated.") }
        if now.timeIntervalSince(lease.issuedAt) > maxAge {
            return reject(.expired, "Lease expired.")
        }
        guard current.generation == lease.generation else {
            return reject(.staleGeneration, "The desktop changed after this observation.")
        }
        if current.secure {
            return reject(.targetChanged, "Protected screen.")
        }

        let window = current.window ?? current.focusedWindow
        guard let window else {
            return reject(.windowChanged, "The intended window is no longer available.")
        }
        guard let focusedWindow = current.focusedWindow else {
            return reject(.focusChanged, "No window has focus.")
        }
        guard focusedWindow.ref == lease.windowRef else {
            return reject(.focusChanged, "Focus moved to another window.")
        }
        guard window.bundleID == lease.bundleID, window.pid == lease.pid, window.token == lease.windowToken else {
            return reject(.focusChanged, "The intended window is not the same window.")
        }
        guard window.bounds == lease.windowBounds, window.display == lease.displayTransform else {
            return reject(.geometryChanged, "Window moved, resized or changed display.")
        }
        guard window.documentID == lease.documentID else {
            return reject(.documentChanged, "The document changed.")
        }
        guard window.browser == lease.browser else {
            return reject(.browserChanged, "The browser context or tab changed.")
        }

        if let fingerprint = lease.targetFingerprint {
            let matches = current.elements.filter { $0.fingerprint == fingerprint && !$0.secure }
            if matches.count != 1 {
                return reject(.targetChanged, "The target is missing or no longer unique.")
            }
            if let targetRef = lease.targetRef, matches[0].ref != targetRef {
                return reject(.staleGeneration, "The target reference belongs to an older observation.")
            }
        }
        return .valid
    }

    private static func reject(_ reason: LeaseInvalidation, _ message: String) -> LeaseValidation {
        .rejected(reason: reason, message: message, freshObservationRequired: true)
    }
}
