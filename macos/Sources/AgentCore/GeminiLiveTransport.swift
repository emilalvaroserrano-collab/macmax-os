import Foundation

/// Minimal WebSocket surface used by `GeminiLiveTransport`. Injecting it keeps reconnect,
/// resume-handle and voice-fallback behavior testable without a network.
public protocol LiveSocket: AnyObject, Sendable {
    func send(_ text: String)
    func cancel()
}

public enum LiveSocketEvent: Equatable, Sendable {
    case opened
    case text(String)
    case closed(code: Int, reason: String)
    case failed(httpStatus: Int?, message: String)
}

public typealias LiveSocketFactory = @Sendable (URLRequest, @escaping @Sendable (LiveSocketEvent) -> Void) -> LiveSocket

public struct LiveTransportError: Error, LocalizedError, Equatable, Sendable {
    public let message: String
    public let fatal: Bool
    public let aboutVoice: Bool

    public init(message: String, fatal: Bool = false, aboutVoice: Bool = false) {
        self.message = message
        self.fatal = fatal
        self.aboutVoice = aboutVoice
    }

    public var errorDescription: String? { message }
}

/// Gemini Live 1 over the BidiGenerateContent WebSocket (§3), mirroring Android
/// `Live1BidiBackend`. The API key travels only in the `x-goog-api-key` header.
public final class GeminiLiveTransport: LiveBackend, @unchecked Sendable {
    public static let defaultURL = URL(
        string: "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    )!

    public static let badKeyMessage = "The service key was refused. Check it in Settings."

    public let events: AsyncStream<LiveEvent>
    private let continuation: AsyncStream<LiveEvent>.Continuation

    private let apiKey: String
    private let config: LiveConfig
    private let url: URL
    private let socketFactory: LiveSocketFactory
    private let maxAttempts: Int
    private let setupTimeout: TimeInterval
    private let initialBackoff: TimeInterval
    private let maxBackoff: TimeInterval
    private let jitterFraction: @Sendable () -> Double
    private let fallbackContext: (@Sendable () -> String?)?

    private let lock = NSLock()
    private let wake = WakeSignal()
    private var closed = false
    private var current: Connection?
    private var pending: Connection?
    private var handle: String?
    private var voiceIndex = 0
    private var nextConnectionID = 0
    private var recoveryTask: Task<Void, Never>?

    public init(
        apiKey: String,
        config: LiveConfig,
        url: URL = GeminiLiveTransport.defaultURL,
        socketFactory: @escaping LiveSocketFactory = GeminiLiveTransport.urlSessionSocket,
        maxAttempts: Int = 12,
        setupTimeout: TimeInterval = 15,
        initialBackoff: TimeInterval = 0.25,
        maxBackoff: TimeInterval = 10,
        jitterFraction: @escaping @Sendable () -> Double = { Double.random(in: 0...0.5) },
        fallbackContext: (@Sendable () -> String?)? = nil
    ) {
        self.apiKey = apiKey
        self.config = config
        self.url = url
        self.socketFactory = socketFactory
        self.maxAttempts = max(1, maxAttempts)
        self.setupTimeout = setupTimeout
        self.initialBackoff = initialBackoff
        self.maxBackoff = maxBackoff
        self.jitterFraction = jitterFraction
        self.fallbackContext = fallbackContext
        self.handle = config.resumeHandle

        var captured: AsyncStream<LiveEvent>.Continuation!
        self.events = AsyncStream<LiveEvent>(bufferingPolicy: .unbounded) { captured = $0 }
        self.continuation = captured
    }

    /// Latest resumption handle reported by the server, for session stores.
    public var resumptionHandle: String? {
        lock.lock()
        defer { lock.unlock() }
        return handle
    }

    // MARK: LiveBackend

    public func connect() async throws {
        if isClosed() { throw LiveTransportError(message: "Connection is closed.") }

        let connection = try await openWithAnyVoice()
        do {
            let old = try install(connection)
            old?.socket.cancel()
        } catch {
            connection.socket.cancel()
            throw error
        }
    }

    private func isClosed() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return closed
    }

    private func install(_ connection: Connection) throws -> Connection? {
        lock.lock()
        defer { lock.unlock() }
        if closed { throw LiveTransportError(message: "Connection is closed.") }
        let old = current
        current = connection
        pending = nil
        return old
    }

    public func sendAudio(_ pcm: Data) {
        send(LiveWireCodec.audio(pcm))
    }

    public func sendText(_ text: String, turnComplete: Bool) {
        send(LiveWireCodec.text(text, turnComplete: turnComplete))
    }

    public func sendImage(_ jpeg: Data) {
        send(LiveWireCodec.image(jpeg))
    }

    public func sendToolResponse(id: String, name: String, response: JSONValue) {
        send(LiveWireCodec.toolResponse(id: id, name: name, response: response))
    }

    public func retryNow() {
        wake.signal()
    }

    public func close() {
        lock.lock()
        if closed {
            lock.unlock()
            return
        }
        closed = true
        let recovery = recoveryTask
        recoveryTask = nil
        let active = current
        current = nil
        let waiting = pending
        pending = nil
        lock.unlock()

        wake.signal()
        recovery?.cancel()
        active?.socket.cancel()
        if waiting !== active {
            waiting?.failBeforeReady(LiveTransportError(message: "Connection is closed."))
            waiting?.socket.cancel()
        }
        continuation.finish()
    }

    // MARK: Connect

    private func openWithAnyVoice() async throws -> Connection {
        while true {
            do {
                return try await open()
            } catch let error as LiveTransportError where error.fatal {
                let hadHandle = currentHandle() != nil
                if hadHandle && !error.aboutVoice {
                    clearHandle()
                    continue
                }
                if !error.aboutVoice || !advanceVoice() {
                    throw error
                }
            } catch {
                throw error
            }
        }
    }

    private func open() async throws -> Connection {
        let id = allocateConnectionID()
        let connection = Connection(id: id)
        var request = URLRequest(url: url)
        request.setValue(apiKey, forHTTPHeaderField: "x-goog-api-key")

        let socket = socketFactory(request) { [weak self, weak connection] event in
            guard let self, let connection else { return }
            if connection.accept(event) {
                self.handle(event, for: connection)
            }
        }
        let buffered = connection.attach(socket: socket)
        if !setPending(connection) {
            socket.cancel()
            throw LiveTransportError(message: "Connection is closed.")
        }

        let timeout = setupTimeout
        let timeoutTask = Task { [weak connection] in
            if timeout > 0 {
                try? await Task.sleep(nanoseconds: UInt64(timeout * 1_000_000_000))
            }
            guard !Task.isCancelled else { return }
            connection?.failBeforeReady(LiveTransportError(message: "The voice service did not answer."))
        }
        defer { timeoutTask.cancel() }

        for event in buffered { handle(event, for: connection) }

        do {
            try await connection.waitReady()
        } catch {
            socket.cancel()
            clearPending(connection)
            throw error
        }
        return connection
    }

    private func allocateConnectionID() -> Int {
        lock.lock()
        defer { lock.unlock() }
        nextConnectionID += 1
        return nextConnectionID
    }

    private func setPending(_ connection: Connection) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard !closed else { return false }
        pending = connection
        return true
    }

    private func clearPending(_ connection: Connection) {
        lock.lock()
        if pending === connection { pending = nil }
        lock.unlock()
    }

    private func currentHandle() -> String? {
        lock.lock()
        defer { lock.unlock() }
        return handle
    }

    private func clearHandle() {
        lock.lock()
        handle = nil
        lock.unlock()
    }

    @discardableResult
    private func advanceVoice() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard voiceIndex + 1 < config.voices.count else { return false }
        voiceIndex += 1
        return true
    }

    // MARK: Socket events

    private func handle(_ event: LiveSocketEvent, for connection: Connection) {
        switch event {
        case .opened:
            lock.lock()
            let resume = handle
            let fallback = resume == nil ? fallbackContext?() : nil
            let voice = (voiceIndex >= 0 && voiceIndex < config.voices.count)
                ? config.voices[voiceIndex]
                : DesktopVoice.fallbackVoiceId
            lock.unlock()
            var setupConfig = config
            if let fallback, !fallback.isEmpty {
                setupConfig.systemInstruction += "\n\n\(fallback)"
            }
            connection.socket.send(LiveWireCodec.setup(setupConfig, handle: resume, voice: voice))

        case let .text(frame):
            handleFrame(frame, for: connection)

        case let .closed(code, reason):
            handleClose(connection, code: code, reason: reason)

        case let .failed(status, message):
            handleFailure(connection, status: status, message: message)
        }
    }

    private func handleFrame(_ text: String, for connection: Connection) {
        guard let frame = LiveWireCodec.parse(text) else { return }
        if frame.setupComplete {
            connection.completeReady(.success(()))
        }
        if isStale(connection) { return }

        if let newHandle = frame.newHandle {
            lock.lock()
            handle = newHandle
            lock.unlock()
        }
        for event in frame.events {
            continuation.yield(event)
        }
        if frame.goAway {
            startRecovery(handover: true)
        }
    }

    private func handleClose(_ connection: Connection, code: Int, reason: String) {
        let error = classifyClose(code: code, reason: reason)
        if connection.failBeforeReady(error) { return }
        guard isCurrent(connection) else { return }
        startRecovery(handover: false)
    }

    private func handleFailure(_ connection: Connection, status: Int?, message: String) {
        let error = classifyFailure(httpStatus: status, message: message)
        if connection.failBeforeReady(error) { return }
        guard isCurrent(connection) else { return }
        startRecovery(handover: false)
    }

    private func isStale(_ connection: Connection) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard let current else { return false }
        return connection !== current && pending !== connection
    }

    private func isCurrent(_ connection: Connection) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        if closed { return false }
        return connection === current || (current == nil && pending === connection)
    }

    private func classifyClose(code: Int, reason: String) -> LiveTransportError {
        let lower = reason.lowercased()
        if lower.contains("quota") {
            return LiveTransportError(
                message: "Your service key has no quota left right now. Try again later, or check your plan with the key's provider.",
                fatal: true
            )
        }
        let keyProblem = reason.range(of: "api.?key", options: [.regularExpression, .caseInsensitive]) != nil
        if code == 1007 || code == 1008 {
            let message = keyProblem ? Self.badKeyMessage : "The voice service refused the conversation (\(code))."
            return LiveTransportError(message: message, fatal: true, aboutVoice: lower.contains("voice"))
        }
        return LiveTransportError(message: "The voice service closed the connection (\(code)).")
    }

    private func classifyFailure(httpStatus: Int?, message: String) -> LiveTransportError {
        if let httpStatus, [400, 401, 403, 404].contains(httpStatus) {
            return LiveTransportError(message: "\(Self.badKeyMessage) (HTTP \(httpStatus))", fatal: true)
        }
        return LiveTransportError(message: "Can't reach the voice service. Check your internet connection.")
    }

    // MARK: Recovery

    private func startRecovery(handover: Bool) {
        lock.lock()
        if closed {
            lock.unlock()
            return
        }
        if let existing = recoveryTask, !existing.isCancelled {
            lock.unlock()
            if !handover { continuation.yield(.reconnecting) }
            return
        }
        let task = Task { [weak self] in
            guard let self else { return }
            await self.runRecovery(handover: handover)
        }
        recoveryTask = task
        lock.unlock()
    }

    private func runRecovery(handover: Bool) async {
        defer { finishRecovery() }
        if !handover {
            continuation.yield(.reconnecting)
        }
        var resumed = hasHandle()

        var wait = initialBackoff
        var lastError: LiveTransportError?
        for attempt in 0..<maxAttempts {
            if isClosed() { return }
            if attempt > 0 {
                let delay = wait + wait * jitterFraction()
                await wake.wait(seconds: delay)
                wait = min(max(wait * 2, initialBackoff), maxBackoff)
            }
            if isClosed() { return }
            do {
                let next = try await open()
                let outcome = installRecovered(next)
                guard outcome.accepted else {
                    next.socket.cancel()
                    return
                }
                outcome.old?.socket.cancel()
                continuation.yield(.reconnected(resumed: resumed))
                return
            } catch let error as LiveTransportError {
                lastError = error
                if isClosed() { return }
                guard error.fatal else { continue }
                if clearHandleForFreshStart() {
                    resumed = false
                    continue
                }
                if error.aboutVoice && advanceVoice() { continue }
                continuation.yield(.closed(reason: error.message, error: true))
                return
            } catch {
                lastError = LiveTransportError(message: error.localizedDescription)
                if isClosed() { return }
            }
        }
        continuation.yield(.closed(reason: lastError?.message ?? "Connection lost.", error: true))
    }

    private func finishRecovery() {
        lock.lock()
        recoveryTask = nil
        lock.unlock()
    }

    private func installRecovered(_ connection: Connection) -> (accepted: Bool, old: Connection?) {
        lock.lock()
        defer { lock.unlock() }
        if closed { return (false, nil) }
        let old = current
        current = connection
        pending = nil
        return (true, old)
    }

    private func hasHandle() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return handle != nil
    }

    @discardableResult
    private func clearHandleForFreshStart() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard handle != nil else { return false }
        handle = nil
        return true
    }

    private func send(_ text: String) {
        lock.lock()
        let connection = current
        lock.unlock()
        connection?.socket.send(text)
    }

    // MARK: Connections

    private final class Connection: @unchecked Sendable {
        enum Readiness {
            case pending
            case ready
            case failed
        }

        let id: Int
        private let lock = NSLock()
        private var socketStorage: LiveSocket?
        private var buffered: [LiveSocketEvent] = []
        private var readiness: Readiness = .pending
        private var failure: Error?
        private var readyContinuation: CheckedContinuation<Void, Error>?

        init(id: Int) {
            self.id = id
        }

        var socket: LiveSocket {
            lock.lock()
            defer { lock.unlock() }
            return socketStorage!
        }

        func attach(socket: LiveSocket) -> [LiveSocketEvent] {
            lock.lock()
            socketStorage = socket
            let events = buffered
            buffered = []
            lock.unlock()
            return events
        }

        /// Returns false while the socket is still being attached; the event is buffered.
        func accept(_ event: LiveSocketEvent) -> Bool {
            lock.lock()
            if socketStorage == nil {
                buffered.append(event)
                lock.unlock()
                return false
            }
            lock.unlock()
            return true
        }

        func completeReady(_ result: Result<Void, Error>) {
            lock.lock()
            guard readiness == .pending else {
                lock.unlock()
                return
            }
            switch result {
            case .success:
                readiness = .ready
                let continuation = readyContinuation
                readyContinuation = nil
                lock.unlock()
                continuation?.resume()
            case let .failure(error):
                readiness = .failed
                failure = error
                let continuation = readyContinuation
                readyContinuation = nil
                lock.unlock()
                continuation?.resume(throwing: error)
            }
        }

        /// True when the connection failed before setup completed.
        @discardableResult
        func failBeforeReady(_ error: Error) -> Bool {
            lock.lock()
            guard readiness == .pending else {
                lock.unlock()
                return false
            }
            readiness = .failed
            failure = error
            let continuation = readyContinuation
            readyContinuation = nil
            lock.unlock()
            continuation?.resume(throwing: error)
            return true
        }

        func waitReady() async throws {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                lock.lock()
                switch readiness {
                case .ready:
                    lock.unlock()
                    continuation.resume()
                case .failed:
                    let error = failure ?? LiveTransportError(message: "Connection failed.")
                    lock.unlock()
                    continuation.resume(throwing: error)
                case .pending:
                    readyContinuation = continuation
                    lock.unlock()
                }
            }
        }
    }

    // MARK: URLSession socket

    public static let urlSessionSocket: LiveSocketFactory = { request, onEvent in
        URLSessionLiveSocket(request: request, onEvent: onEvent)
    }
}

/// Small wake signal for reconnect backoff. A signal that arrives before the wait is kept so
/// `retryNow()` always shortens the next wait.
private final class WakeSignal: @unchecked Sendable {
    private let lock = NSLock()
    private var pending = false
    private var waiters: [UUID: CheckedContinuation<Void, Never>] = [:]

    func signal() {
        lock.lock()
        pending = true
        let continuations = Array(waiters.values)
        waiters.removeAll()
        lock.unlock()
        for continuation in continuations {
            continuation.resume()
        }
    }

    private func consumePending() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard pending else { return false }
        pending = false
        return true
    }

    /// True when a signal was already waiting and consumed.
    private func register(_ id: UUID, continuation: CheckedContinuation<Void, Never>) -> Bool {
        lock.lock()
        if pending {
            pending = false
            lock.unlock()
            return true
        }
        waiters[id] = continuation
        lock.unlock()
        return false
    }

    func wait(seconds: TimeInterval) async {
        if consumePending() { return }

        let id = UUID()
        await withTaskGroup(of: Void.self) { group in
            group.addTask { [weak self] in
                await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
                    guard let self else {
                        continuation.resume()
                        return
                    }
                    if self.register(id, continuation: continuation) {
                        continuation.resume()
                    }
                }
            }
            group.addTask { [weak self] in
                let clamped = max(0, seconds)
                try? await Task.sleep(nanoseconds: UInt64(clamped * 1_000_000_000))
                self?.release(id)
            }
            await group.next()
            group.cancelAll()
            release(id)
        }
    }

    private func release(_ id: UUID) {
        lock.lock()
        let continuation = waiters.removeValue(forKey: id)
        lock.unlock()
        continuation?.resume()
    }
}

public final class URLSessionLiveSocket: NSObject, LiveSocket, URLSessionWebSocketDelegate, URLSessionTaskDelegate, @unchecked Sendable {
    private let onEvent: @Sendable (LiveSocketEvent) -> Void
    private var session: URLSession!
    private var task: URLSessionWebSocketTask!
    private let lock = NSLock()
    private var ended = false

    public init(request: URLRequest, onEvent: @escaping @Sendable (LiveSocketEvent) -> Void) {
        self.onEvent = onEvent
        super.init()
        let configuration = URLSessionConfiguration.default
        let session = URLSession(configuration: configuration, delegate: self, delegateQueue: nil)
        self.session = session
        let task = session.webSocketTask(with: request)
        self.task = task
        task.resume()
        receiveNext()
    }

    public func send(_ text: String) {
        task.send(.string(text)) { [weak self] error in
            if let error {
                self?.finish(.failed(httpStatus: nil, message: error.localizedDescription))
            }
        }
    }

    public func cancel() {
        lock.lock()
        let alreadyEnded = ended
        ended = true
        lock.unlock()
        if !alreadyEnded {
            task.cancel(with: .goingAway, reason: nil)
        }
        session.invalidateAndCancel()
    }

    private func receiveNext() {
        task.receive { [weak self] result in
            guard let self else { return }
            switch result {
            case let .success(message):
                let text: String?
                switch message {
                case let .string(value):
                    text = value
                case let .data(data):
                    text = String(data: data, encoding: .utf8)
                @unknown default:
                    text = nil
                }
                if let text {
                    self.onEvent(.text(text))
                }
                self.receiveNext()
            case let .failure(error):
                let status = (self.task.response as? HTTPURLResponse)?.statusCode
                self.finish(.failed(httpStatus: status, message: error.localizedDescription))
            }
        }
    }

    private func finish(_ event: LiveSocketEvent) {
        lock.lock()
        if ended {
            lock.unlock()
            return
        }
        ended = true
        lock.unlock()
        session?.invalidateAndCancel()
        onEvent(event)
    }

    public func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol protocol: String?) {
        lock.lock()
        let isEnded = ended
        lock.unlock()
        if !isEnded { onEvent(.opened) }
    }

    public func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didCloseWith closeCode: URLSessionWebSocketTask.CloseCode, reason: Data?) {
        let text = reason.flatMap { String(data: $0, encoding: .utf8) } ?? ""
        let code = closeCode == .invalid ? 1006 : closeCode.rawValue
        finish(.closed(code: code, reason: text))
    }

    public func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let error else { return }
        let status = (task.response as? HTTPURLResponse)?.statusCode
        finish(.failed(httpStatus: status, message: error.localizedDescription))
    }
}
