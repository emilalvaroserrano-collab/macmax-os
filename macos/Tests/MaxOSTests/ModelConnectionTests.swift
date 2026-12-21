import AgentCore
import Foundation

// MARK: - Test fixtures

private final class FakeLiveSocket: LiveSocket, @unchecked Sendable {
    private let lock = NSLock()
    private let onEvent: @Sendable (LiveSocketEvent) -> Void
    private var frames: [String] = []
    private var cancelledFlag = false

    init(onEvent: @escaping @Sendable (LiveSocketEvent) -> Void) {
        self.onEvent = onEvent
    }

    func send(_ text: String) {
        lock.lock()
        frames.append(text)
        lock.unlock()
    }

    func cancel() {
        lock.lock()
        cancelledFlag = true
        lock.unlock()
    }

    func emit(_ event: LiveSocketEvent) {
        onEvent(event)
    }

    var sent: [String] {
        lock.lock()
        defer { lock.unlock() }
        return frames
    }

    var isCancelled: Bool {
        lock.lock()
        defer { lock.unlock() }
        return cancelledFlag
    }
}

private final class SocketRecorder: @unchecked Sendable {
    private let lock = NSLock()
    private var requestList: [URLRequest] = []
    private var socketList: [FakeLiveSocket] = []

    var factory: LiveSocketFactory {
        { [weak self] request, onEvent in
            let socket = FakeLiveSocket(onEvent: onEvent)
            guard let self else { return socket }
            self.lock.lock()
            self.requestList.append(request)
            self.socketList.append(socket)
            self.lock.unlock()
            return socket
        }
    }

    func requests() -> [URLRequest] {
        lock.lock()
        defer { lock.unlock() }
        return requestList
    }

    func sockets() -> [FakeLiveSocket] {
        lock.lock()
        defer { lock.unlock() }
        return socketList
    }
}

private final class LiveEventLog: @unchecked Sendable {
    private let lock = NSLock()
    private var items: [LiveEvent] = []

    func append(_ event: LiveEvent) {
        lock.lock()
        items.append(event)
        lock.unlock()
    }

    func snapshot() -> [LiveEvent] {
        lock.lock()
        defer { lock.unlock() }
        return items
    }

    func waitFor(timeout: TimeInterval = 2, _ predicate: @escaping @Sendable ([LiveEvent]) -> Bool) async -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if predicate(snapshot()) { return true }
            try? await Task.sleep(nanoseconds: 5_000_000)
        }
        return predicate(snapshot())
    }
}

private final class SessionEventLog: @unchecked Sendable {
    private let lock = NSLock()
    private var items: [AgentSessionEvent] = []

    func append(_ event: AgentSessionEvent) {
        lock.lock()
        items.append(event)
        lock.unlock()
    }

    func snapshot() -> [AgentSessionEvent] {
        lock.lock()
        defer { lock.unlock() }
        return items
    }

    func contains(_ event: AgentSessionEvent) -> Bool {
        snapshot().contains(event)
    }

    func waitFor(timeout: TimeInterval = 2, _ predicate: @escaping @Sendable ([AgentSessionEvent]) -> Bool) async -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if predicate(snapshot()) { return true }
            try? await Task.sleep(nanoseconds: 5_000_000)
        }
        return predicate(snapshot())
    }
}

private struct SentText: Equatable, Sendable {
    let text: String
    let turnComplete: Bool
}

private struct SentToolResponse: Equatable, Sendable {
    let id: String
    let name: String
    let response: JSONValue
}

private final class FakeLiveBackend: LiveBackend, @unchecked Sendable {
    let events: AsyncStream<LiveEvent>
    private let continuation: AsyncStream<LiveEvent>.Continuation
    private let lock = NSLock()
    private let connectError: Error?
    private var textList: [SentText] = []
    private var responseList: [SentToolResponse] = []
    private var audioList: [Data] = []
    private var imageList: [Data] = []
    private var connectedFlag = false
    private var closedFlag = false

    init(connectError: Error? = nil) {
        self.connectError = connectError
        var captured: AsyncStream<LiveEvent>.Continuation!
        self.events = AsyncStream<LiveEvent>(bufferingPolicy: .unbounded) { captured = $0 }
        self.continuation = captured
    }

    func connect() async throws {
        if let connectError { throw connectError }
        markConnected()
    }

    private func markConnected() {
        lock.lock()
        connectedFlag = true
        lock.unlock()
    }

    func sendAudio(_ pcm: Data) {
        lock.lock()
        audioList.append(pcm)
        lock.unlock()
    }

    func sendText(_ text: String, turnComplete: Bool) {
        lock.lock()
        textList.append(SentText(text: text, turnComplete: turnComplete))
        lock.unlock()
    }

    func sendImage(_ jpeg: Data) {
        lock.lock()
        imageList.append(jpeg)
        lock.unlock()
    }

    func sendToolResponse(id: String, name: String, response: JSONValue) {
        lock.lock()
        responseList.append(SentToolResponse(id: id, name: name, response: response))
        lock.unlock()
    }

    func close() {
        lock.lock()
        closedFlag = true
        lock.unlock()
        continuation.finish()
    }

    func emit(_ event: LiveEvent) {
        continuation.yield(event)
    }

    var connected: Bool {
        lock.lock()
        defer { lock.unlock() }
        return connectedFlag
    }

    var closed: Bool {
        lock.lock()
        defer { lock.unlock() }
        return closedFlag
    }

    func texts() -> [SentText] {
        lock.lock()
        defer { lock.unlock() }
        return textList
    }

    func responses() -> [SentToolResponse] {
        lock.lock()
        defer { lock.unlock() }
        return responseList
    }

    func audios() -> [Data] {
        lock.lock()
        defer { lock.unlock() }
        return audioList
    }
}

private final class Counter: @unchecked Sendable {
    private let lock = NSLock()
    private var value = 0

    func increment() -> Int {
        lock.lock()
        defer { lock.unlock() }
        value += 1
        return value
    }

    var count: Int {
        lock.lock()
        defer { lock.unlock() }
        return value
    }
}

// MARK: - Tests

enum ModelConnectionTests {
    static let tests: [TestDefinition] = [
        // Keychain key validation
        TestDefinition(name: "ModelConnectionTests.apiKeyNormalization") { recorder in
            do {
                recorder.equal(try ApiKey.normalize("  test-key_123  \n"), "test-key_123", "trims surrounding whitespace")
                recorder.equal(try ApiKey.normalize("AIza-tail"), "AIza-tail", "keeps key characters")
            } catch {
                recorder.fail("unexpected throw: \(error)")
            }
            for raw in ["", "   ", "with space", "line\nbreak"] {
                do {
                    _ = try ApiKey.normalize(raw)
                    recorder.fail("invalid key accepted: \(raw.debugDescription)")
                } catch let error as ApiKeyValidationError {
                    recorder.check(error == .empty || error == .invalidCharacters, "typed validation error")
                } catch {
                    recorder.fail("unexpected error \(error)")
                }
            }
        },

        // Transport: setup request, header and payload
        TestDefinition(name: "ModelConnectionTests.transportConnectSendsHeaderAndSetup") { recorder in
            let socketLog = SocketRecorder()
            let config = LiveConfig(
                voices: ["Leda", "Zephyr", "Fola"],
                systemInstruction: "Be brief.",
                functionDeclarations: [
                    ToolSchema(
                        name: "inspect",
                        description: "Read focused window",
                        parameters: .object(["type": .string("OBJECT")])
                    ),
                ]
            )
            let transport = GeminiLiveTransport(apiKey: "test-key", config: config, socketFactory: socketLog.factory)
            defer { transport.close() }
            let connectTask = Task { try await transport.connect() }
            do {
                let appeared = await waitUntil { socketLog.sockets().count == 1 }
                recorder.check(appeared, "socket requested")
                guard let socket = socketLog.sockets().first else { return }
                socket.emit(.opened)
                let sent = await waitUntil { socket.sent.count == 1 }
                recorder.check(sent, "setup sent after open")

                guard let request = socketLog.requests().first else {
                    recorder.fail("request missing")
                    return
                }
                recorder.equal(request.value(forHTTPHeaderField: "x-goog-api-key"), "test-key", "key travels in header")
                recorder.check(!(request.url?.absoluteString.contains("test-key") ?? true), "key never appears in URL")
                recorder.equal(request.url?.absoluteString, GeminiLiveTransport.defaultURL.absoluteString, "endpoint URL")

                guard let frame = socket.sent.first, let setup = jsonObject(frame)["setup"] as? [String: Any] else {
                    recorder.fail("setup frame missing")
                    return
                }
                recorder.equal(setup["model"] as? String, "models/gemini-live-1", "model")
                let generation = setup["generationConfig"] as? [String: Any]
                recorder.equal(generation?["responseModalities"] as? [String], ["AUDIO"], "audio response modality")
                recorder.equal(generation?["mediaResolution"] as? String, "MEDIA_RESOLUTION_MEDIUM", "media resolution")
                recorder.equal((generation?["thinkingConfig"] as? [String: Any])?["thinkingLevel"] as? String, "MINIMAL", "minimal thinking")
                let speech = generation?["speechConfig"] as? [String: Any]
                let voiceConfig = speech?["voiceConfig"] as? [String: Any]
                let prebuilt = voiceConfig?["prebuiltVoiceConfig"] as? [String: Any]
                recorder.equal(prebuilt?["voiceName"] as? String, "Leda", "first voice selected")
                let parts = (setup["systemInstruction"] as? [String: Any])?["parts"] as? [[String: Any]]
                recorder.equal(parts?.first?["text"] as? String, "Be brief.", "system instruction")
                recorder.check(setup["contextWindowCompression"] != nil, "context compression configured")
                recorder.check(setup["inputAudioTranscription"] != nil, "input transcription enabled")
                recorder.check(setup["outputAudioTranscription"] != nil, "output transcription enabled")
                let sessionResumption = setup["sessionResumption"] as? [String: Any]
                recorder.check(sessionResumption != nil, "session resumption object present")
                recorder.equal(sessionResumption?["handle"] as? String, nil, "no handle on first connect")
                let tools = setup["tools"] as? [[String: Any]] ?? []
                recorder.check(tools.contains { $0["googleSearch"] != nil }, "google search declared")
                let declarations = tools.compactMap { $0["functionDeclarations"] as? [[String: Any]] }.flatMap { $0 }
                recorder.equal(declarations.count, 1, "one function declaration")
                recorder.equal(declarations.first?["name"] as? String, "inspect", "tool name")
                recorder.equal(declarations.first?["behavior"] as? String, "BLOCKING", "tool behavior blocks")

                socket.emit(.text(#"{"setupComplete":{}}"#))
                try await connectTask.value
                recorder.check(!socket.isCancelled, "socket stays open after connect")
                transport.close()
                recorder.check(socket.isCancelled, "close cancels the socket")
            } catch {
                recorder.fail("connect threw: \(error)")
                transport.close()
            }
        },

        TestDefinition(name: "ModelConnectionTests.transportSetupTimeoutFails") { recorder in
            let socketLog = SocketRecorder()
            let transport = GeminiLiveTransport(
                apiKey: "test-key",
                config: LiveConfig(systemInstruction: "sys"),
                socketFactory: socketLog.factory,
                setupTimeout: 0.08
            )
            defer { transport.close() }
            let task = Task { try await transport.connect() }
            let appeared = await waitUntil { socketLog.sockets().count == 1 }
            recorder.check(appeared, "socket requested")
            guard let socket = socketLog.sockets().first else { return }
            socket.emit(.opened)
            _ = await waitUntil { socket.sent.count == 1 }
            do {
                try await task.value
                recorder.fail("connect should time out without setupComplete")
            } catch let error as LiveTransportError {
                recorder.check(error.message.contains("did not answer"), "timeout message")
            } catch {
                recorder.fail("unexpected error: \(error)")
            }
            recorder.check(socket.isCancelled, "timed-out socket cancelled")
        },

        TestDefinition(name: "ModelConnectionTests.transportRejectsBadKeyFatal") { recorder in
            let socketLog = SocketRecorder()
            let transport = GeminiLiveTransport(
                apiKey: "bad-key",
                config: LiveConfig(systemInstruction: "sys"),
                socketFactory: socketLog.factory,
                setupTimeout: 1
            )
            defer { transport.close() }
            let task = Task { try await transport.connect() }
            let appeared = await waitUntil { socketLog.sockets().count == 1 }
            recorder.check(appeared, "socket requested")
            guard let socket = socketLog.sockets().first else { return }
            socket.emit(.opened)
            _ = await waitUntil { socket.sent.count == 1 }
            socket.emit(.closed(code: 1008, reason: "API key not valid"))
            do {
                try await task.value
                recorder.fail("connect should fail on refused key")
            } catch let error as LiveTransportError {
                recorder.check(error.fatal, "key refusal is fatal")
                recorder.check(error.message.contains("service key was refused"), "key refusal message")
            } catch {
                recorder.fail("unexpected error: \(error)")
            }
            recorder.equal(socketLog.sockets().count, 1, "bad key is not retried")
        },

        TestDefinition(name: "ModelConnectionTests.transportFallsBackToNextVoice") { recorder in
            let socketLog = SocketRecorder()
            let config = LiveConfig(voices: ["Leda", "Zephyr", "Fola"], systemInstruction: "sys")
            let transport = GeminiLiveTransport(apiKey: "test-key", config: config, socketFactory: socketLog.factory, setupTimeout: 1)
            defer { transport.close() }
            let task = Task { try await transport.connect() }
            do {
                _ = await waitUntil { socketLog.sockets().count == 1 }
                guard let first = socketLog.sockets().first else { recorder.fail("first socket missing"); return }
                first.emit(.opened)
                _ = await waitUntil { first.sent.count == 1 }
                first.emit(.closed(code: 1008, reason: "voice not supported"))
                let secondAppeared = await waitUntil { socketLog.sockets().count == 2 }
                recorder.check(secondAppeared, "second socket opened after voice refusal")
                recorder.check(first.isCancelled, "first socket cancelled")
                guard let second = socketLog.sockets().dropFirst().first else { recorder.fail("second socket missing"); return }
                second.emit(.opened)
                _ = await waitUntil { second.sent.count == 1 }
                recorder.equal(setupVoiceName(second.sent.first), "Zephyr", "fallback voice")
                second.emit(.text(#"{"setupComplete":{}}"#))
                try await task.value
                recorder.check(transport.resumptionHandle == nil, "no handle on fresh connect")
            } catch {
                recorder.fail("unexpected throw: \(error)")
            }
        },

        TestDefinition(name: "ModelConnectionTests.transportParsesEventsAndCancellation") { recorder in
            let socketLog = SocketRecorder()
            let transport = GeminiLiveTransport(apiKey: "k", config: LiveConfig(systemInstruction: "sys"), socketFactory: socketLog.factory, setupTimeout: 1)
            defer { transport.close() }
            let eventLog = LiveEventLog()
            let collector = Task { for await event in transport.events { eventLog.append(event) } }
            defer { collector.cancel() }
            let connectTask = Task { try await transport.connect() }
            do {
                _ = await waitUntil { socketLog.sockets().count == 1 }
                guard let socket = socketLog.sockets().first else { recorder.fail("socket missing"); return }
                socket.emit(.opened)
                _ = await waitUntil { socket.sent.count == 1 }
                socket.emit(.text(#"{"setupComplete":{}}"#))
                try await connectTask.value

                socket.emit(.text(#"{"sessionResumptionUpdate":{"resumable":true,"newHandle":"h-1"}}"#))
                let handleStored = await waitUntil { transport.resumptionHandle == "h-1" }
                recorder.check(handleStored, "resumption handle stored")

                socket.emit(.text(#"{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AQIDBA=="}}]},"outputTranscription":{"text":"Hi"},"turnComplete":true},"usageMetadata":{"promptTokensDetails":[{"modality":"TEXT","tokenCount":5}],"responseTokensDetails":[{"modality":"AUDIO","tokenCount":3},{"modality":"TEXT","tokenCount":2}],"thoughtsTokenCount":4}}"#))
                socket.emit(.text(#"{"serverContent":{"inputTranscription":{"text":"hello"},"interrupted":true}}"#))
                socket.emit(.text(#"{"toolCall":{"functionCalls":[{"id":"fc1","name":"inspect","args":{"a":1}}]}}"#))
                socket.emit(.text(#"{"toolCallCancellation":{"ids":["fc1"]}}"#))

                let expected: [LiveEvent] = [
                    .audioChunk(Data([1, 2, 3, 4])),
                    .outputTranscript("Hi"),
                    .turnComplete,
                    .usageUpdate(Usage(audioOutTokens: 3, textInTokens: 5, textOutTokens: 6)),
                    .interrupted,
                    .inputTranscript("hello"),
                    .toolCalls([ToolCall(id: "fc1", name: "inspect", args: .object(["a": .number(1)]))]),
                    .toolCancelled(["fc1"]),
                ]
                let arrived = await eventLog.waitFor { $0.count >= expected.count }
                recorder.check(arrived, "events arrived")
                let snapshot = eventLog.snapshot()
                if snapshot.count >= expected.count {
                    recorder.equal(Array(snapshot.prefix(expected.count)), expected, "decoded events in order")
                } else {
                    recorder.fail("expected \(expected.count) events, got \(snapshot.count)")
                }
            } catch {
                recorder.fail("unexpected throw: \(error)")
            }
        },

        TestDefinition(name: "ModelConnectionTests.transportReconnectsWithResumeHandle") { recorder in
            let socketLog = SocketRecorder()
            let transport = GeminiLiveTransport(
                apiKey: "k",
                config: LiveConfig(systemInstruction: "sys"),
                socketFactory: socketLog.factory,
                maxAttempts: 3,
                setupTimeout: 1,
                initialBackoff: 0.01,
                maxBackoff: 0.02,
                jitterFraction: { 0 }
            )
            defer { transport.close() }
            let eventLog = LiveEventLog()
            let collector = Task { for await event in transport.events { eventLog.append(event) } }
            defer { collector.cancel() }
            let connectTask = Task { try await transport.connect() }
            do {
                _ = await waitUntil { socketLog.sockets().count == 1 }
                guard let first = socketLog.sockets().first else { recorder.fail("first socket missing"); return }
                first.emit(.opened)
                _ = await waitUntil { first.sent.count == 1 }
                first.emit(.text(#"{"setupComplete":{}}"#))
                try await connectTask.value
                first.emit(.text(#"{"sessionResumptionUpdate":{"resumable":true,"newHandle":"h-1"}}"#))
                _ = await waitUntil { transport.resumptionHandle == "h-1" }

                first.emit(.failed(httpStatus: nil, message: "offline"))
                _ = await eventLog.waitFor { $0.contains(.reconnecting) }
                let secondAppeared = await waitUntil { socketLog.sockets().count == 2 }
                recorder.check(secondAppeared, "recovery socket requested")
                guard let second = socketLog.sockets().dropFirst().first else { recorder.fail("second socket missing"); return }
                second.emit(.opened)
                _ = await waitUntil { second.sent.count == 1 }
                recorder.equal(setupResumeHandle(second.sent.first), "h-1", "resumes with saved handle")
                second.emit(.text(#"{"setupComplete":{}}"#))
                let reconnected = await eventLog.waitFor { $0.contains(.reconnected(resumed: true)) }
                recorder.check(reconnected, "reconnected(resumed: true) reported")
                recorder.check(first.isCancelled, "old socket cancelled after new ready")
            } catch {
                recorder.fail("unexpected throw: \(error)")
            }
        },

        TestDefinition(name: "ModelConnectionTests.transportClearsStaleResumeHandle") { recorder in
            let socketLog = SocketRecorder()
            let transport = GeminiLiveTransport(
                apiKey: "k",
                config: LiveConfig(systemInstruction: "sys"),
                socketFactory: socketLog.factory,
                maxAttempts: 3,
                setupTimeout: 1,
                initialBackoff: 0.01,
                maxBackoff: 0.02,
                jitterFraction: { 0 }
            )
            defer { transport.close() }
            let eventLog = LiveEventLog()
            let collector = Task { for await event in transport.events { eventLog.append(event) } }
            defer { collector.cancel() }
            let connectTask = Task { try await transport.connect() }
            do {
                _ = await waitUntil { socketLog.sockets().count == 1 }
                guard let first = socketLog.sockets().first else { recorder.fail("first socket missing"); return }
                first.emit(.opened)
                _ = await waitUntil { first.sent.count == 1 }
                first.emit(.text(#"{"setupComplete":{}}"#))
                try await connectTask.value
                first.emit(.text(#"{"sessionResumptionUpdate":{"resumable":true,"newHandle":"stale"}}"#))
                _ = await waitUntil { transport.resumptionHandle == "stale" }

                first.emit(.closed(code: 1006, reason: ""))
                _ = await eventLog.waitFor { $0.contains(.reconnecting) }
                _ = await waitUntil { socketLog.sockets().count == 2 }
                guard let second = socketLog.sockets().dropFirst().first else { recorder.fail("second socket missing"); return }
                second.emit(.opened)
                _ = await waitUntil { second.sent.count == 1 }
                recorder.equal(setupResumeHandle(second.sent.first), "stale", "first recovery offers stale handle")
                second.emit(.closed(code: 1008, reason: "Session not found"))

                let thirdAppeared = await waitUntil { socketLog.sockets().count == 3 }
                recorder.check(thirdAppeared, "fresh connection attempted after rejected handle")
                guard let third = socketLog.sockets().dropFirst(2).first else { recorder.fail("third socket missing"); return }
                third.emit(.opened)
                _ = await waitUntil { third.sent.count == 1 }
                recorder.equal(setupResumeHandle(third.sent.first), nil, "fresh setup omits stale handle")
                third.emit(.text(#"{"setupComplete":{}}"#))
                let reconnected = await eventLog.waitFor { $0.contains(.reconnected(resumed: false)) }
                recorder.check(reconnected, "reconnected(resumed: false) reported")
                recorder.check(transport.resumptionHandle == nil, "stale handle cleared")
            } catch {
                recorder.fail("unexpected throw: \(error)")
            }
        },

        TestDefinition(name: "ModelConnectionTests.transportGoAwayHandsOver") { recorder in
            let socketLog = SocketRecorder()
            let transport = GeminiLiveTransport(
                apiKey: "k",
                config: LiveConfig(systemInstruction: "sys"),
                socketFactory: socketLog.factory,
                maxAttempts: 3,
                setupTimeout: 1,
                initialBackoff: 0.01,
                maxBackoff: 0.02,
                jitterFraction: { 0 }
            )
            defer { transport.close() }
            let eventLog = LiveEventLog()
            let collector = Task { for await event in transport.events { eventLog.append(event) } }
            defer { collector.cancel() }
            let connectTask = Task { try await transport.connect() }
            do {
                _ = await waitUntil { socketLog.sockets().count == 1 }
                guard let first = socketLog.sockets().first else { recorder.fail("first socket missing"); return }
                first.emit(.opened)
                _ = await waitUntil { first.sent.count == 1 }
                first.emit(.text(#"{"setupComplete":{}}"#))
                try await connectTask.value
                first.emit(.text(#"{"sessionResumptionUpdate":{"resumable":true,"newHandle":"h-2"}}"#))
                _ = await waitUntil { transport.resumptionHandle == "h-2" }

                first.emit(.text(#"{"goAway":{}}"#))
                let secondAppeared = await waitUntil { socketLog.sockets().count == 2 }
                recorder.check(secondAppeared, "handover socket requested")
                guard let second = socketLog.sockets().dropFirst().first else { recorder.fail("second socket missing"); return }
                second.emit(.opened)
                _ = await waitUntil { second.sent.count == 1 }
                recorder.check(!first.isCancelled, "old socket keeps working until new setup completes")
                second.emit(.text(#"{"setupComplete":{}}"#))
                let reconnected = await eventLog.waitFor { $0.contains(.reconnected(resumed: true)) }
                recorder.check(reconnected, "handover reconnected")
                recorder.check(first.isCancelled, "old socket retired after handover")
                recorder.check(!eventLog.snapshot().contains(.reconnecting), "planned handover does not report a drop")
            } catch {
                recorder.fail("unexpected throw: \(error)")
            }
        },

        TestDefinition(name: "ModelConnectionTests.transportRetryNowSkipsBackoff") { recorder in
            let socketLog = SocketRecorder()
            let transport = GeminiLiveTransport(
                apiKey: "k",
                config: LiveConfig(systemInstruction: "sys"),
                socketFactory: socketLog.factory,
                maxAttempts: 3,
                setupTimeout: 1,
                initialBackoff: 1.5,
                maxBackoff: 1.5,
                jitterFraction: { 0 }
            )
            defer { transport.close() }
            let connectTask = Task { try await transport.connect() }
            do {
                _ = await waitUntil { socketLog.sockets().count == 1 }
                guard let first = socketLog.sockets().first else { recorder.fail("first socket missing"); return }
                first.emit(.opened)
                _ = await waitUntil { first.sent.count == 1 }
                first.emit(.text(#"{"setupComplete":{}}"#))
                try await connectTask.value

                first.emit(.failed(httpStatus: nil, message: "offline"))
                _ = await waitUntil { socketLog.sockets().count == 2 }
                guard let second = socketLog.sockets().dropFirst().first else { recorder.fail("second socket missing"); return }
                second.emit(.failed(httpStatus: nil, message: "still offline"))
                let started = Date()
                transport.retryNow()
                let thirdAppeared = await waitUntil(timeout: 0.8) { socketLog.sockets().count == 3 }
                let elapsed = Date().timeIntervalSince(started)
                recorder.check(thirdAppeared, "retryNow opened the next socket")
                recorder.check(elapsed < 1.0, "retryNow skipped the 1.5s backoff (took \(elapsed)s)")
                if let third = socketLog.sockets().dropFirst(2).first {
                    third.emit(.opened)
                    _ = await waitUntil { third.sent.count == 1 }
                    third.emit(.text(#"{"setupComplete":{}}"#))
                }
            } catch {
                recorder.fail("unexpected throw: \(error)")
            }
        },

        // LiveSession: typed turns, events, tools, takeover and reconnect
        TestDefinition(name: "ModelConnectionTests.sessionSendsTypedGoalAndStreamsTranscripts") { recorder in
            try await typedGoalAndTranscriptTest(recorder)
        },

        TestDefinition(name: "ModelConnectionTests.sessionDispatchesToolAndRejectsDuplicate") { recorder in
            try await toolDispatchTest(recorder)
        },

        TestDefinition(name: "ModelConnectionTests.sessionCancelsTakesOverAndPauses") { recorder in
            try await cancellationTest(recorder)
        },

        TestDefinition(name: "ModelConnectionTests.sessionSendsResumeContextOnlyWhenHistoryLost") { recorder in
            try await reconnectContextTest(recorder)
        },

        TestDefinition(name: "ModelConnectionTests.sessionReportsConnectFailure") { recorder in
            try await connectFailureTest(recorder)
        },

        // Captured wire fixtures
        TestDefinition(name: "ModelConnectionTests.capturedWireFramesMatchCodec") { recorder in
            do {
                let wire = TestPaths.repoRoot.appendingPathComponent("docs/wire")
                let setupText = try String(contentsOf: wire.appendingPathComponent("setup.json"), encoding: .utf8)
                let setupRoot = jsonObject(setupText)
                let setup = setupRoot["setup"] as? [String: Any]
                recorder.equal(setup?["model"] as? String, "models/gemini-live-1", "captured model")
                recorder.equal(LiveWireCodec.toolNames(setupText), ["get_weather"], "captured tool names")
                recorder.check(LiveWireCodec.describeSetup(setupText).contains("voice=Fola"), "captured voice")

                let setupComplete = try String(contentsOf: wire.appendingPathComponent("setupComplete.json"), encoding: .utf8)
                recorder.equal(LiveWireCodec.parse(setupComplete)?.setupComplete, true, "setupComplete parses")

                let transcript = try String(contentsOf: wire.appendingPathComponent("serverContent-transcript.json"), encoding: .utf8)
                recorder.equal(LiveWireCodec.parse(transcript)?.events, [.outputTranscript(" degrees.")], "output transcript parses")

                let turnComplete = try String(contentsOf: wire.appendingPathComponent("serverContent-turnComplete.json"), encoding: .utf8)
                recorder.equal(
                    LiveWireCodec.parse(turnComplete)?.events,
                    [.turnComplete, .usageUpdate(Usage(audioOutTokens: 94, textInTokens: 356, textOutTokens: 147))],
                    "turnComplete and usage parse"
                )

                let toolCall = try String(contentsOf: wire.appendingPathComponent("toolCall.json"), encoding: .utf8)
                recorder.equal(
                    LiveWireCodec.parse(toolCall)?.events,
                    [.toolCalls([ToolCall(id: "fc_17387811893494281372", name: "get_weather", args: .object(["city": .string("Manila")]))])],
                    "toolCall parses"
                )

                let clientContentFixture = try String(contentsOf: wire.appendingPathComponent("clientContent.json"), encoding: .utf8)
                let encodedText = LiveWireCodec.text("What is the weather in Manila right now? Call the get_weather tool.")
                recorder.check(
                    NSDictionary(dictionary: jsonObject(encodedText)).isEqual(to: jsonObject(clientContentFixture)),
                    "clientContent frame matches capture"
                )

                let response = JSONValue.object([
                    "result": .object([
                        "city": .string("Manila"),
                        "temperatureC": .number(29),
                        "condition": .string("humid and cloudy"),
                    ]),
                ])
                let encodedResponse = LiveWireCodec.toolResponse(id: "fc_17387811893494281372", name: "get_weather", response: response)
                let responseFixture = try String(contentsOf: wire.appendingPathComponent("toolResponse.json"), encoding: .utf8)
                recorder.check(
                    NSDictionary(dictionary: jsonObject(encodedResponse)).isEqual(to: jsonObject(responseFixture)),
                    "toolResponse frame matches capture"
                )

                let realtime = jsonObject(LiveWireCodec.audio(Data([1, 2, 3])))
                let audio = (realtime["realtimeInput"] as? [String: Any])?["audio"] as? [String: Any]
                recorder.equal(audio?["mimeType"] as? String, "audio/pcm;rate=16000", "input audio mime")
                recorder.equal(audio?["data"] as? String, "AQID", "input audio base64")

                let image = jsonObject(LiveWireCodec.image(Data([4, 5])))
                let video = (image["realtimeInput"] as? [String: Any])?["video"] as? [String: Any]
                recorder.equal(video?["mimeType"] as? String, "image/jpeg", "image mime")
                recorder.equal(video?["data"] as? String, "BAU=", "image base64")

                let serverAudioFixture = try String(contentsOf: wire.appendingPathComponent("serverContent.json"), encoding: .utf8)
                let parts = ((jsonObject(serverAudioFixture)["serverContent"] as? [String: Any])?["modelTurn"] as? [String: Any])?["parts"] as? [[String: Any]]
                let inline = parts?.first?["inlineData"] as? [String: Any]
                recorder.equal(inline?["mimeType"] as? String, "audio/pcm;rate=24000", "captured output mime")
            } catch {
                recorder.fail("fixture read failed: \(error)")
            }
        },
    ]

    // MARK: Helpers

    private static func waitUntil(timeout: TimeInterval = 2, _ condition: @escaping @Sendable () -> Bool) async -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            try? await Task.sleep(nanoseconds: 5_000_000)
        }
        return condition()
    }

    private static func jsonObject(_ text: String) -> [String: Any] {
        guard let data = text.data(using: .utf8),
              let raw = try? JSONSerialization.jsonObject(with: data),
              let object = raw as? [String: Any]
        else { return [:] }
        return object
    }

    private static func setupVoiceName(_ frame: String?) -> String? {
        guard let frame,
              let setup = jsonObject(frame)["setup"] as? [String: Any],
              let generation = setup["generationConfig"] as? [String: Any],
              let speech = generation["speechConfig"] as? [String: Any],
              let voice = speech["voiceConfig"] as? [String: Any],
              let prebuilt = voice["prebuiltVoiceConfig"] as? [String: Any]
        else { return nil }
        return prebuilt["voiceName"] as? String
    }

    private static func setupResumeHandle(_ frame: String?) -> String? {
        guard let frame,
              let setup = jsonObject(frame)["setup"] as? [String: Any],
              let resumption = setup["sessionResumption"] as? [String: Any]
        else { return nil }
        return resumption["handle"] as? String
    }

    // MARK: LiveSession async scenarios

    @MainActor
    private static func typedGoalAndTranscriptTest(_ recorder: TestRecorder) async throws {
        let backend = FakeLiveBackend()
        let registry = try ManifestTests.registry()
        let log = SessionEventLog()
        let session = LiveSession(backend: backend, registry: registry)
        session.onEvent = { log.append($0) }
        try await session.start(firstMessage: "Open Notes")
        recorder.check(backend.connected, "connected")
        recorder.equal(backend.texts(), [SentText(text: "Open Notes", turnComplete: true)], "typed goal sent")
        recorder.check(log.contains(.connecting), "connecting emitted")
        recorder.check(log.contains(.listening), "listening emitted")
        recorder.check(log.contains(.transcriptLine(speaker: .you, text: "Open Notes")), "typed transcript line emitted")

        backend.emit(.audioChunk(Data([9, 8])))
        backend.emit(.inputTranscript("hel"))
        backend.emit(.inputTranscript("lo"))
        backend.emit(.outputTranscript("Hi "))
        backend.emit(.outputTranscript("there"))
        backend.emit(.turnComplete)
        let arrived = await log.waitFor {
            $0.contains(.transcriptLine(speaker: .you, text: "hello"))
                && $0.contains(.transcriptLine(speaker: .max, text: "Hi there"))
                && $0.contains(.turnComplete)
        }
        recorder.check(arrived, "transcripts flushed on turnComplete")
        let events = log.snapshot()
        recorder.check(events.contains(.audio(Data([9, 8]))), "audio chunk forwarded")
        recorder.check(events.contains(.userDraft("hel")), "partial user transcript emitted")
        recorder.check(events.contains(.assistantDraft("Hi ")), "partial assistant transcript emitted")
        recorder.check(!events.contains(.usage(Usage())), "usage is not emitted without server metadata")

        backend.emit(.outputTranscript("Partial answer"))
        backend.emit(.interrupted)
        let interrupted = await log.waitFor { $0.contains(.interrupted) }
        recorder.check(interrupted, "interrupted emitted")
        recorder.check(log.contains(.transcriptLine(speaker: .max, text: "Partial answer")), "partial answer flushed on interrupt")

        session.close()
        recorder.check(backend.closed, "backend closed")
        recorder.check(log.contains(.closed(reason: nil, error: false)), "closed event emitted")
    }

    @MainActor
    private static func toolDispatchTest(_ recorder: TestRecorder) async throws {
        let backend = FakeLiveBackend()
        let calls = Counter()
        let registry = try ManifestTests.registry(handlers: [
            "inspect": ClosureToolHandler { call in
                _ = calls.increment()
                return .done("Read the window", data: .object(["scope": .string(call.args["scope"]?.stringValue ?? "")]))
            },
        ])
        let log = SessionEventLog()
        let session = LiveSession(backend: backend, registry: registry)
        session.onEvent = { log.append($0) }
        try await session.start()
        let call = ToolCall(id: "c1", name: "inspect", args: .object(["scope": .string("focused")]))
        backend.emit(.toolCalls([call]))
        let responded = await waitUntil { backend.responses().count == 1 }
        recorder.check(responded, "tool response sent")
        if let response = backend.responses().first {
            recorder.equal(response.id, "c1", "call id preserved")
            recorder.equal(response.name, "inspect", "call name preserved")
            recorder.equal(response.response["status"]?.stringValue, "done", "tool status")
            recorder.equal(response.response["summary"]?.stringValue, "Read the window", "tool summary")
            recorder.equal(response.response["data"]?["scope"]?.stringValue, "focused", "tool data")
        }
        recorder.equal(calls.count, 1, "handler dispatched once")
        let resultEvent = await log.waitFor {
            $0.contains(.toolResult(ToolResult(status: .done, summary: "Read the window", data: .object(["scope": .string("focused")]))))
        }
        recorder.check(resultEvent, "tool result emitted")

        backend.emit(.toolCalls([call]))
        let duplicate = await waitUntil { backend.responses().count == 2 }
        recorder.check(duplicate, "duplicate answered")
        if backend.responses().count == 2 {
            let second = backend.responses()[1]
            recorder.equal(second.response["status"]?.stringValue, "blocked", "duplicate blocked")
            recorder.equal(second.response["data"]?["reason"]?.stringValue, "duplicate_call", "duplicate reason")
        }
        recorder.equal(calls.count, 1, "duplicate did not dispatch handler")
        session.close()
    }

    @MainActor
    private static func cancellationTest(_ recorder: TestRecorder) async throws {
        let backend = FakeLiveBackend()
        let annotateStarted = Counter()
        let inspectCalls = Counter()
        let registry = try ManifestTests.registry(handlers: [
            "annotate": ClosureToolHandler { _ in
                _ = annotateStarted.increment()
                try? await Task.sleep(nanoseconds: 120_000_000)
                return .done("Highlighted Save")
            },
            "inspect": ClosureToolHandler { _ in
                _ = inspectCalls.increment()
                return .done("Read")
            },
        ])
        let log = SessionEventLog()
        let session = LiveSession(backend: backend, registry: registry)
        session.onEvent = { log.append($0) }
        try await session.start()

        backend.emit(.toolCalls([ToolCall(id: "slow", name: "annotate")]))
        _ = await waitUntil { annotateStarted.count == 1 }
        backend.emit(.toolCancelled(["slow"]))
        let cancelled = await waitUntil { backend.responses().count == 1 }
        recorder.check(cancelled, "cancelled tool answered")
        if let response = backend.responses().first {
            recorder.equal(response.response["status"]?.stringValue, "cancelled", "late result reported cancelled")
            recorder.equal(response.response["data"]?["previous_summary"]?.stringValue, "Highlighted Save", "previous summary included")
        }

        session.takeOver()
        backend.emit(.toolCalls([ToolCall(id: "after-takeover", name: "inspect")]))
        let blocked = await waitUntil { backend.responses().count == 2 }
        recorder.check(blocked, "takeover tool call answered")
        if backend.responses().count == 2 {
            let response = backend.responses()[1]
            recorder.equal(response.response["status"]?.stringValue, "cancelled", "takeover cancels tool call")
            recorder.equal(response.response["summary"]?.stringValue, "The user took over.", "takeover summary")
        }
        recorder.equal(inspectCalls.count, 0, "tool handler never ran during takeover")

        let audioBefore = backend.audios().count
        backend.emit(.audioChunk(Data([1])))
        try? await Task.sleep(nanoseconds: 30_000_000)
        recorder.check(!log.contains(.audio(Data([1]))), "audio ignored during takeover")
        session.sendAudio(Data([2]))
        recorder.equal(backend.audios().count, audioBefore, "microphone frames ignored during takeover")

        session.resumeAfterTakeover()
        let resumedText = backend.texts().last?.text ?? ""
        recorder.check(resumedText.hasPrefix("(Max OS update) The user handed control back."), "resume sends context update")
        recorder.check(log.contains(.listening), "resume reports listening")

        session.pause()
        session.sendAudio(Data([3]))
        recorder.equal(backend.audios().count, audioBefore, "microphone frames ignored while paused")
        session.send("New goal")
        recorder.check(backend.texts().contains(SentText(text: "New goal", turnComplete: true)), "new typed goal clears pause")
        recorder.check(log.contains(.transcriptLine(speaker: .you, text: "New goal")), "new goal transcribed")
        session.sendAudio(Data([4]))
        recorder.equal(backend.audios().count, audioBefore + 1, "audio resumes after new typed goal")
        session.sendImage(Data([5]))
        session.close()
    }

    @MainActor
    private static func reconnectContextTest(_ recorder: TestRecorder) async throws {
        let backend = FakeLiveBackend()
        let registry = try ManifestTests.registry()
        let log = SessionEventLog()
        let session = LiveSession(backend: backend, registry: registry)
        session.onEvent = { log.append($0) }
        try await session.start()
        session.send("first")
        recorder.equal(backend.texts().count, 1, "first typed turn sent")
        backend.emit(.reconnecting)
        backend.emit(.reconnected(resumed: false))
        let sentContext = await waitUntil { backend.texts().count == 2 }
        recorder.check(sentContext, "lost-history reconnect sends context update")
        let context = backend.texts().last?.text ?? ""
        recorder.check(context.hasPrefix("(Max OS update) Resumed after a disconnect."), "context prefix")
        recorder.check(context.contains("You: first"), "context carries recent transcript")
        recorder.check(log.contains(.reconnecting), "reconnecting emitted")
        recorder.check(log.contains(.reconnected(resumed: false)), "reconnected(resumed: false) emitted")

        backend.emit(.reconnected(resumed: true))
        let resumed = await log.waitFor { $0.contains(.reconnected(resumed: true)) }
        recorder.check(resumed, "resumed reconnect emitted")
        try? await Task.sleep(nanoseconds: 20_000_000)
        recorder.equal(backend.texts().count, 2, "resumed reconnect does not send a context update")
        session.close()
    }

    @MainActor
    private static func connectFailureTest(_ recorder: TestRecorder) async throws {
        let error = LiveTransportError(message: "The service key was refused. Check it in Settings. (HTTP 403)", fatal: true)
        let backend = FakeLiveBackend(connectError: error)
        let registry = try ManifestTests.registry()
        let log = SessionEventLog()
        let session = LiveSession(backend: backend, registry: registry)
        session.onEvent = { log.append($0) }
        do {
            try await session.start()
            recorder.fail("start should throw")
        } catch let thrown as LiveTransportError {
            recorder.equal(thrown.message, error.message, "original error preserved")
        } catch {
            recorder.fail("unexpected error: \(error)")
        }
        recorder.check(backend.closed, "backend closed after failed connect")
        recorder.check(log.contains(.closed(reason: error.message, error: true)), "closed(error) event emitted")
    }
}
