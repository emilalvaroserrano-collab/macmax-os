import Foundation

public enum TranscriptSpeaker: String, Equatable, Sendable {
    case you
    case max
}

public enum AgentSessionEvent: Equatable, Sendable {
    case connecting
    case listening
    case reconnecting
    case reconnected(resumed: Bool)
    case audio(Data)
    case userDraft(String)
    case assistantDraft(String)
    case transcriptLine(speaker: TranscriptSpeaker, text: String)
    case interrupted
    case turnComplete
    case working
    case toolResult(ToolResult)
    case usage(Usage)
    case closed(reason: String?, error: Bool)
}

/// Live model session: forwards typed turns and tool results, routes model tool calls through
/// `ToolRegistry`, and enforces takeover/pause/cancellation semantics independently of the UI.
@MainActor
public final class LiveSession {
    public let backend: LiveBackend
    public let registry: ToolRegistry
    public var onEvent: ((AgentSessionEvent) -> Void)?

    private var closed = false
    private var takenOver = false
    private var paused = false
    private var controlRevision = 0
    private var activeCalls = 0
    private var eventTask: Task<Void, Never>?
    private var recentCallIDs = Set<String>()
    private var cancelledCallIDs = Set<String>()
    private var inFlightCallIDs = Set<String>()
    private var userDraft = ""
    private var maxDraft = ""
    private var pendingTypedText: String?
    private var recentTranscript: [String] = []

    public init(backend: LiveBackend, registry: ToolRegistry) {
        self.backend = backend
        self.registry = registry
    }

    public var phaseIsWorking: Bool { activeCalls > 0 }
    public var isTakenOver: Bool { takenOver }
    public var isPaused: Bool { paused }

    /// Connects and optionally sends the first typed goal. Throws the connection error after
    /// emitting `.closed(..., error: true)`.
    public func start(firstMessage: String? = nil) async throws {
        guard !closed else { return }
        onEvent?(.connecting)
        if eventTask == nil {
            let backend = backend
            eventTask = Task { [weak self] in
                for await event in backend.events {
                    guard !Task.isCancelled else { break }
                    self?.handle(event)
                }
            }
        }
        do {
            try await backend.connect()
        } catch {
            let reason = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
            finish(reason: reason, error: true)
            throw error
        }
        guard !closed else { return }
        onEvent?(.listening)
        if let firstMessage {
            send(firstMessage)
        }
    }

    /// A typed turn is user content, never a synthetic voice transcript.
    public func send(_ raw: String) {
        guard !closed else { return }
        let text = String(raw.trimmingCharacters(in: .whitespacesAndNewlines).prefix(2000))
        guard !text.isEmpty else { return }
        controlRevision += 1
        takenOver = false
        paused = false
        flushDrafts()
        pendingTypedText = text
        onEvent?(.transcriptLine(speaker: .you, text: text))
        recentTranscript.append("You: \(text)")
        trimTranscript()
        onEvent?(.listening)
        backend.sendText(text, turnComplete: true)
    }

    public func sendAudio(_ pcm: Data) {
        guard !closed, !paused, !takenOver, !pcm.isEmpty else { return }
        backend.sendAudio(pcm)
    }

    public func sendImage(_ jpeg: Data) {
        guard !closed, !paused, !takenOver, !jpeg.isEmpty else { return }
        backend.sendImage(jpeg)
    }

    public func pause() {
        guard !closed else { return }
        paused = true
        controlRevision += 1
        flushDrafts()
    }

    public func takeOver() {
        guard !closed else { return }
        takenOver = true
        paused = false
        controlRevision += 1
        flushDrafts()
    }

    public func resumeAfterTakeover() {
        guard !closed else { return }
        takenOver = false
        paused = false
        controlRevision += 1
        onEvent?(.listening)
        backend.sendText("(Max OS update) The user handed control back. Read the current screen before continuing. Never repeat completed actions.", turnComplete: true)
    }

    public func close() {
        finish(reason: nil, error: false)
    }

    // MARK: Events

    private func handle(_ event: LiveEvent) {
        if closed { return }
        if takenOver {
            switch event {
            case let .toolCalls(calls):
                for call in calls {
                    let result = ToolResult.cancelled("The user took over.")
                    onEvent?(.toolResult(result))
                    backend.sendToolResponse(id: call.id, name: call.name, response: result.jsonValue)
                }
            case let .usageUpdate(usage):
                onEvent?(.usage(usage))
            case let .closed(reason, error):
                finish(reason: error ? (reason ?? "Connection closed.") : reason, error: error)
            default:
                break
            }
            return
        }

        switch event {
        case let .audioChunk(data):
            if !paused { onEvent?(.audio(data)) }

        case let .inputTranscript(text):
            guard !paused else { return }
            userDraft += text
            onEvent?(.userDraft(String(userDraft.suffix(160))))

        case let .outputTranscript(text):
            guard !paused else { return }
            maxDraft += text
            onEvent?(.assistantDraft(String(maxDraft.suffix(4000))))

        case .interrupted:
            controlRevision += 1
            flushDrafts()
            pendingTypedText = nil
            onEvent?(.interrupted)

        case .turnComplete:
            flushDrafts()
            pendingTypedText = nil
            onEvent?(.turnComplete)

        case let .toolCalls(calls):
            flushDrafts()
            for call in calls {
                runTool(call)
            }

        case let .toolCancelled(ids):
            for id in ids where inFlightCallIDs.contains(id) {
                cancelledCallIDs.insert(id)
            }

        case let .usageUpdate(usage):
            onEvent?(.usage(usage))

        case .reconnecting:
            flushDrafts()
            pendingTypedText = nil
            onEvent?(.reconnecting)

        case let .reconnected(resumed):
            if !resumed && !closed {
                let notes = recentTranscript.suffix(12).joined(separator: "\n")
                if !notes.isEmpty {
                    backend.sendText("(Max OS update) Resumed after a disconnect. Conversation so far, as notes:\n\(notes)", turnComplete: true)
                }
            }
            onEvent?(.reconnected(resumed: resumed))

        case let .closed(reason, error):
            finish(reason: error ? (reason ?? "Connection closed.") : reason, error: error)
        }
    }

    private func runTool(_ call: ToolCall) {
        if !call.id.isEmpty {
            if recentCallIDs.contains(call.id) {
                let duplicate = ToolResult.blocked("Duplicate request. Check the current state before proceeding.", reason: "duplicate_call")
                backend.sendToolResponse(id: call.id, name: call.name, response: duplicate.jsonValue)
                return
            }
            recentCallIDs.insert(call.id)
            if recentCallIDs.count > 512, let first = recentCallIDs.first {
                recentCallIDs.remove(first)
            }
        }
        if takenOver || paused {
            let result = takenOver ? ToolResult.cancelled("The user took over.") : ToolResult.cancelled("Paused.")
            onEvent?(.toolResult(result))
            backend.sendToolResponse(id: call.id, name: call.name, response: result.jsonValue)
            return
        }
        let revision = controlRevision
        activeCalls += 1
        if !call.id.isEmpty { inFlightCallIDs.insert(call.id) }
        onEvent?(.working)
        Task { @MainActor [weak self] in
            guard let self else { return }
            let raw = await self.registry.dispatch(call)
            guard !self.closed else { return }
            self.activeCalls = max(0, self.activeCalls - 1)
            if !call.id.isEmpty { self.inFlightCallIDs.remove(call.id) }
            let wasCancelled = self.cancelledCallIDs.remove(call.id) != nil
            let stale = self.takenOver || self.paused || revision != self.controlRevision || wasCancelled
            let result = stale
                ? ToolResult.cancelled("Cancelled before completion.", data: .object(["previous_summary": .string(raw.summary)]))
                : raw
            self.onEvent?(.toolResult(result))
            self.backend.sendToolResponse(id: call.id, name: call.name, response: result.jsonValue)
            if self.activeCalls == 0 && !self.takenOver && !self.paused {
                self.onEvent?(.listening)
            }
        }
    }

    private func flushDrafts() {
        let user = userDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        userDraft = ""
        if !user.isEmpty {
            let duplicate = user == pendingTypedText
            pendingTypedText = nil
            if !duplicate {
                recentTranscript.append("You: \(user)")
                trimTranscript()
                onEvent?(.transcriptLine(speaker: .you, text: user))
            }
        }
        let max = maxDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        maxDraft = ""
        if !max.isEmpty {
            recentTranscript.append("Max: \(max)")
            trimTranscript()
            onEvent?(.transcriptLine(speaker: .max, text: max))
        }
        if user.isEmpty { onEvent?(.userDraft("")) }
        if max.isEmpty { onEvent?(.assistantDraft("")) }
    }

    private func trimTranscript() {
        if recentTranscript.count > 24 {
            recentTranscript.removeFirst(recentTranscript.count - 24)
        }
    }

    private func finish(reason: String?, error: Bool) {
        guard !closed else { return }
        flushDrafts()
        closed = true
        onEvent?(.closed(reason: reason, error: error))
        backend.close()
        eventTask?.cancel()
        eventTask = nil
    }
}

public extension ToolResult {
    var jsonValue: JSONValue {
        guard let data = try? JSONEncoder().encode(self),
              let value = try? JSONDecoder().decode(JSONValue.self, from: data)
        else {
            return .object([
                "status": .string(status.rawValue),
                "summary": .string(summary),
            ])
        }
        return value
    }
}
