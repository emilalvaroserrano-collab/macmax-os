import Foundation

public enum EffectKind: String, Codable, Equatable, Sendable {
    case externalSend = "external_send"
    case destructive
    case purchase
    case localWrite = "local_write"
}

public struct ConfirmationBinding: Codable, Equatable, Sendable {
    public let effectKind: EffectKind
    public let targets: [String]
    public let contentDigest: String
    public let revision: Revision

    public init(effectKind: EffectKind, targets: [String], contentDigest: String, revision: Revision) {
        self.effectKind = effectKind
        self.targets = targets
        self.contentDigest = contentDigest
        self.revision = revision
    }
}

public enum ConfirmationEvidence: Equatable, Sendable {
    case approveTap(targetFingerprint: String)
    case spokenYes(afterQuestion: Bool)
}

public struct PendingConfirmation: Equatable, Sendable {
    public let id: ConfirmationID
    public let binding: ConfirmationBinding
    public let question: String
    public let createdAt: Date
    public let expiresAt: Date
    public internal(set) var approvedByTap: Bool
    public internal(set) var approvedBySpeech: Bool
    public internal(set) var consumed: Bool
}

public enum ConfirmationDecision: Equatable, Sendable {
    case approved
    case rejected(reason: String)
}

/// Local 30-second approval holds. The model cannot supply proof of consent: evidence is
/// recorded by the app (Approve tap) or by the local transcript tail (spoken yes).
public final class AuthorizationBroker: @unchecked Sendable {
    public static let holdDuration: TimeInterval = 30

    private let lock = NSLock()
    private let clock: () -> Date
    private var pending: [ConfirmationID: PendingConfirmation] = [:]

    public init(clock: @escaping () -> Date = Date.init) {
        self.clock = clock
    }

    public func request(_ binding: ConfirmationBinding, question: String) -> PendingConfirmation {
        lock.lock()
        defer { lock.unlock() }
        let now = clock()
        let id = ConfirmationID("c-\(UUID().uuidString.prefix(8))")
        let confirmation = PendingConfirmation(
            id: id,
            binding: binding,
            question: question,
            createdAt: now,
            expiresAt: now.addingTimeInterval(Self.holdDuration),
            approvedByTap: false,
            approvedBySpeech: false,
            consumed: false
        )
        pending[id] = confirmation
        return confirmation
    }

    @discardableResult
    public func record(_ evidence: ConfirmationEvidence, for id: ConfirmationID) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard var confirmation = pending[id], !confirmation.consumed, clock() <= confirmation.expiresAt else {
            return false
        }
        switch evidence {
        case let .approveTap(targetFingerprint):
            guard !targetFingerprint.isEmpty else { return false }
            confirmation.approvedByTap = true
        case let .spokenYes(afterQuestion):
            guard afterQuestion else { return false }
            confirmation.approvedBySpeech = true
        }
        pending[id] = confirmation
        return true
    }

    public func consume(
        id: ConfirmationID,
        task: TaskState,
        binding: ConfirmationBinding,
        now: Date? = nil
    ) -> ConfirmationDecision {
        lock.lock()
        defer { lock.unlock() }
        let current = now ?? clock()
        guard var confirmation = pending[id] else {
            return .rejected(reason: "unknown_confirmation")
        }
        if confirmation.consumed { return .rejected(reason: "already_used") }
        if current > confirmation.expiresAt { return .rejected(reason: "expired") }
        if task.cancelled { return .rejected(reason: "cancelled") }
        if task.userTookOver { return .rejected(reason: "user_took_over") }
        if confirmation.binding.revision != task.revision || binding.revision != task.revision {
            return .rejected(reason: "revision_changed")
        }
        if confirmation.binding != binding {
            return .rejected(reason: "binding_changed")
        }

        switch confirmation.binding.effectKind {
        case .purchase:
            guard confirmation.approvedBySpeech && confirmation.approvedByTap else {
                return .rejected(reason: "requires_spoken_yes_and_approve_tap")
            }
        case .externalSend, .destructive, .localWrite:
            guard confirmation.approvedBySpeech || confirmation.approvedByTap else {
                return .rejected(reason: "missing_confirmation")
            }
        }

        confirmation.consumed = true
        pending[id] = confirmation
        return .approved
    }

    public func invalidate(_ id: ConfirmationID) {
        lock.lock()
        defer { lock.unlock() }
        pending.removeValue(forKey: id)
    }

    public func invalidateAll() {
        lock.lock()
        defer { lock.unlock() }
        pending.removeAll()
    }

    public func pendingCount() -> Int {
        lock.lock()
        defer { lock.unlock() }
        let now = clock()
        return pending.values.filter { !$0.consumed && now <= $0.expiresAt }.count
    }
}
