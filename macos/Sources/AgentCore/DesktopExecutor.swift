import Foundation

public struct ExecutedAction: Equatable, Sendable {
    public let actionID: ActionID
    public let result: ToolResult
    public let freshObservation: Observation?
    public let dispatched: Bool

    public init(actionID: ActionID, result: ToolResult, freshObservation: Observation? = nil, dispatched: Bool) {
        self.actionID = actionID
        self.result = result
        self.freshObservation = freshObservation
        self.dispatched = dispatched
    }
}

/// Wraps a DesktopController with the local recheck rules. Any rejected lease returns a
/// fresh observation and never reaches the controller's input path.
public final class DesktopExecutor: @unchecked Sendable {
    public let controller: DesktopController

    public init(controller: DesktopController) {
        self.controller = controller
    }

    public func observe(_ scope: DesktopScope) async throws -> Observation {
        try await controller.observe(scope)
    }

    public func resolve(_ query: TargetQuery, in snapshot: Observation) throws -> TargetRef {
        try controller.resolve(query, in: snapshot)
    }

    public func execute(
        _ action: DesktopAction,
        lease: InputLease,
        task: TaskState,
        current: Observation
    ) async -> ExecutedAction {
        let actionID = ActionID(UUID().uuidString)
        let validation = LeaseValidator.validate(lease, task: task, current: current)
        if case let .rejected(reason, message, _) = validation {
            let fresh = try? await controller.observe(.focusedWindow)
            return ExecutedAction(
                actionID: actionID,
                result: .failed(
                    message,
                    reason: "stale_target",
                    data: .object([
                        "lease_reason": .string(reason.rawValue),
                        "fresh_generation": .number(Double(fresh?.generation.rawValue ?? -1)),
                        "fresh_observation": .string(fresh?.compactLines() ?? ""),
                    ])
                ),
                freshObservation: fresh,
                dispatched: false
            )
        }
        let result = await controller.perform(action, under: lease)
        return ExecutedAction(actionID: actionID, result: result, freshObservation: nil, dispatched: true)
    }

    public func stop(_ task: TaskID) async {
        await controller.stop(task)
    }
}
