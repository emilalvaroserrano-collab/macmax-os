import Foundation

public enum SessionPhase: String, Codable, Equatable, Sendable {
    case idle
    case listening
    case working
    case paused
    case takenOver
}

public struct StopReport: Equatable, Sendable {
    public let cancelledTasks: [TaskID]
    public let dispatchedActions: [ActionID]
    public let releasedInputLease: Bool
    public let alreadyEnded: Bool

    public var summary: String {
        if alreadyEnded { return "Already stopped." }
        if dispatchedActions.isEmpty {
            return "Stopped \(cancelledTasks.count) task(s) before any input was dispatched."
        }
        return "Stopped \(cancelledTasks.count) task(s). \(dispatchedActions.count) action(s) were already dispatched and may have taken effect."
    }
}

/// Session ownership and revision model. Stop is local and independent of the model or network.
public final class SessionControl: @unchecked Sendable {
    private let lock = NSLock()
    private var phase: SessionPhase = .idle
    private var tasks: [TaskID: TaskState] = [:]
    private var pendingCallbacks: [String] = []
    private var dispatched: [ActionID: TaskID] = [:]
    private var settled: Set<ActionID> = []
    private var inputLeaseActive = false
    private var stopCount = 0

    public init() {}

    public var currentPhase: SessionPhase {
        lock.lock()
        defer { lock.unlock() }
        return phase
    }

    public func startListening() {
        lock.lock()
        defer { lock.unlock() }
        phase = .listening
    }

    @discardableResult
    public func beginTask(_ taskID: TaskID) -> TaskState {
        lock.lock()
        defer { lock.unlock() }
        let state = TaskState(taskID: taskID)
        tasks[taskID] = state
        if phase == .listening || phase == .idle { phase = .working }
        return state
    }

    /// A correction increments the revision and invalidates old callbacks and leases.
    @discardableResult
    public func correctTask(_ taskID: TaskID) -> TaskState? {
        lock.lock()
        defer { lock.unlock() }
        guard let existing = tasks[taskID] else { return nil }
        let corrected = existing.corrected()
        tasks[taskID] = corrected
        pendingCallbacks.removeAll()
        inputLeaseActive = false
        phase = .working
        return corrected
    }

    public func task(_ taskID: TaskID) -> TaskState? {
        lock.lock()
        defer { lock.unlock() }
        return tasks[taskID]
    }

    public func isCurrent(taskID: TaskID, revision: Revision) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard let task = tasks[taskID] else { return false }
        return task.revision == revision && !task.cancelled && !task.userTookOver && phase != .paused && phase != .takenOver
    }

    public func registerPendingCallback(_ id: String) {
        lock.lock()
        defer { lock.unlock() }
        pendingCallbacks.append(id)
    }

    /// Returns true only if the callback still belongs to the current session state.
    public func acceptCallback(_ id: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard phase == .listening || phase == .working else { return false }
        guard pendingCallbacks.contains(id) else { return false }
        pendingCallbacks.removeAll { $0 == id }
        return true
    }

    public func noteDispatched(_ actionID: ActionID, taskID: TaskID) {
        lock.lock()
        defer { lock.unlock() }
        dispatched[actionID] = taskID
        inputLeaseActive = true
    }

    public func noteSettled(_ actionID: ActionID) {
        lock.lock()
        defer { lock.unlock() }
        settled.insert(actionID)
        inputLeaseActive = !dispatched.keys.contains { !settled.contains($0) }
    }

    public func dispatchedActionIDs() -> [ActionID] {
        lock.lock()
        defer { lock.unlock() }
        return Array(dispatched.keys)
    }

    /// Pause releases holds and discards pending callbacks.
    public func pause() {
        lock.lock()
        defer { lock.unlock() }
        guard phase != .idle else { return }
        phase = .paused
        pendingCallbacks.removeAll()
        inputLeaseActive = false
    }

    /// Takeover cancels work and approvals, stops sharing and suspends input.
    public func takeOver() -> [TaskID] {
        lock.lock()
        defer { lock.unlock() }
        phase = .takenOver
        pendingCallbacks.removeAll()
        inputLeaseActive = false
        var cancelled: [TaskID] = []
        for (id, var task) in tasks {
            let updated = task.takingOver().cancelling()
            tasks[id] = updated
            cancelled.append(id)
            task.cancelled = true
        }
        return cancelled
    }

    /// Explicit return after takeover: a fresh observation is required before acting again.
    public func resumeAfterTakeover() {
        lock.lock()
        defer { lock.unlock() }
        guard phase == .takenOver else { return }
        phase = .listening
        forward = newSessionToken()
    }

    private var forward = 0

    private func newSessionToken() -> Int {
        forward += 1
        return forward
    }

    /// Local stop: cancels everything immediately and reports what was already dispatched.
    public func stop() -> StopReport {
        lock.lock()
        defer { lock.unlock() }
        stopCount += 1
        let alreadyEnded = phase == .idle
        let cancelled = tasks.keys.sorted { $0.rawValue < $1.rawValue }
        for (id, var task) in tasks {
            task.cancelled = true
            tasks[id] = task
        }
        let alreadyDispatched = dispatched.keys.sorted { $0.rawValue < $1.rawValue }
        pendingCallbacks.removeAll()
        inputLeaseActive = false
        phase = .idle
        tasks.removeAll()
        dispatched.removeAll()
        settled.removeAll()
        return StopReport(
            cancelledTasks: cancelled,
            dispatchedActions: alreadyDispatched,
            releasedInputLease: true,
            alreadyEnded: alreadyEnded
        )
    }

    public func end() -> StopReport {
        stop()
    }
}
