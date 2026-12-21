import AgentCore
import ApplicationServices
import Combine
import Foundation

@MainActor
public final class AppModel: ObservableObject {
    @Published public private(set) var phase: SessionPhase = .idle
    @Published public var statusText: String = "Ready."
    @Published public private(set) var lastResult: ToolResult?
    @Published public var goalText: String = ""
    @Published public private(set) var transcript: [String] = []
    @Published public private(set) var userDraft: String = ""
    @Published public private(set) var assistantDraft: String = ""
    @Published public private(set) var totalUsage = Usage()
    @Published public private(set) var permissions = PermissionSnapshot()
    @Published public private(set) var capabilities: CapabilityMatrix
    @Published public var preferences: DesktopPreferences {
        didSet { persistPreferences() }
    }
    @Published public var finderQuery: String = ""
    @Published public private(set) var isHighlighting = false
    @Published public var modelConfigured = false
    @Published public var playwrightHelperAvailable = false
    @Published public private(set) var stopShortcut: HotKeyShortcut

    public let session = SessionControl()
    public let broker = AuthorizationBroker()
    public let observer = AXDesktopObserver()
    public let overlay = HighlightOverlayController()
    public let finderHighlight: FinderHighlightService
    public let permissionCenter = PermissionCenter()
    public lazy var registry: ToolRegistry? = {
        guard let manifest = try? ToolManifest.bundled() else { return nil }
        let handlers: [String: ToolHandler] = [
            "inspect": ClosureToolHandler { [weak self] _ in
                guard let self else { return .failed("App is closed.", reason: "no_app") }
                return await self.inspectFocusedWindow()
            },
            "annotate": ClosureToolHandler { [weak self] call in
                guard let self else { return .failed("App is closed.", reason: "no_app") }
                let label = call.args["target_label"]?.stringValue ?? call.args["label"]?.stringValue ?? ""
                let hint = call.args["hint"]?.stringValue ?? ""
                return await self.annotateCurrentWindow(targetLabel: label, hint: hint)
            },
            "whats_happening": ClosureToolHandler { [weak self] _ in
                guard let self else { return .failed("App is closed.", reason: "no_app") }
                return await self.currentStatusResult()
            },
            "stop_task": ClosureToolHandler { [weak self] _ in
                guard let self else { return .failed("App is closed.", reason: "no_app") }
                return await self.localStopResult()
            },
            "end_session": ClosureToolHandler { [weak self] _ in
                guard let self else { return .failed("App is closed.", reason: "no_app") }
                return await self.localStopResult()
            },
        ]
        return try? ToolRegistry(manifest: manifest, handlers: handlers)
    }()
    private let hotKey = GlobalHotKey()
    private var highlightTask: Task<Void, Never>?
    private let apiKeyStore: ApiKeyStore
    private let audio = MacAudioEngine()
    private var liveSession: LiveSession?
    private var micForwardTask: Task<Void, Never>?
    private var statusShowsToolResult = false

    private let preferencesKey = "MaxOSDesktopPreferences"
    private let stopShortcutKey = "MaxOSStopShortcut"

    public init(apiKeyStore: ApiKeyStore = KeychainApiKeyStore()) {
        self.apiKeyStore = apiKeyStore
        let defaults = UserDefaults.standard
        let loadedPreferences: DesktopPreferences
        if let data = defaults.data(forKey: preferencesKey),
           let decoded = try? JSONDecoder().decode(DesktopPreferences.self, from: data) {
            loadedPreferences = decoded.normalized()
        } else {
            loadedPreferences = DesktopPreferences()
        }
        let loadedShortcut: HotKeyShortcut
        if let data = defaults.data(forKey: stopShortcutKey),
           let decoded = try? JSONDecoder().decode(HotKeyShortcut.self, from: data) {
            loadedShortcut = decoded
        } else {
            loadedShortcut = .defaultStop
        }
        self.preferences = loadedPreferences
        self.stopShortcut = loadedShortcut
        let snapshot = PermissionCenter().snapshot()
        self.permissions = snapshot
        let hasKey = (try? apiKeyStore.loadKey()) != nil
        self.modelConfigured = hasKey
        self.statusText = hasKey
            ? "Model key loaded from Keychain. Type a goal or start a voice session."
            : "No model key yet. Add your voice service API key in Settings."
        self.capabilities = CapabilityMatrix.evaluate(
            permissions: snapshot,
            modelConfigured: hasKey,
            playwrightHelperAvailable: false,
            controlMode: loadedPreferences.controlMode
        )
        self.finderHighlight = FinderHighlightService(observer: observer, overlay: overlay)

        installHotKey()
        refreshPermissions()
        audio.setGain(loadedPreferences.voiceGain)
        startMicForwarding()
    }

    // MARK: Model connection

    @discardableResult
    public func saveModelKey(_ raw: String) -> String? {
        do {
            let normalized = try ApiKey.normalize(raw)
            try apiKeyStore.saveKey(normalized)
            modelConfigured = true
            refreshCapabilities()
            statusText = "Voice service key saved in Keychain. Type a goal to connect."
            return nil
        } catch {
            let message = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
            statusText = message
            return message
        }
    }

    public func clearModelKey() {
        do {
            try apiKeyStore.deleteKey()
        } catch {
            statusText = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
            return
        }
        closeLiveSession()
        audio.stop()
        modelConfigured = false
        refreshCapabilities()
        phase = .idle
        statusText = "Voice service key removed from Keychain."
    }

    private func makeBackend() -> GeminiLiveTransport? {
        guard let key = try? apiKeyStore.loadKey() else { return nil }
        let voice = DesktopVoice.named(preferences.voiceName)
        let config = LiveConfig(
            model: LiveConfig.defaultModel,
            voices: voice.providerVoiceIds,
            thinkingLevel: "MINIMAL",
            googleSearch: true,
            systemInstruction: buildSystemInstruction(voice: voice),
            functionDeclarations: registry?.declarations() ?? []
        )
        return GeminiLiveTransport(apiKey: key, config: config)
    }

    private func buildSystemInstruction(voice: DesktopVoice) -> String {
        let notes = preferences.customInstructions.trimmingCharacters(in: .whitespacesAndNewlines)
        return DesktopInstructions.build(InstructionInput(
            enabledTools: registry?.enabledToolNames() ?? [],
            capabilities: capabilities,
            controlMode: preferences.controlMode,
            voiceName: voice.name,
            notes: notes.isEmpty ? [] : [notes]
        ))
    }

    private func startAudioForSession() {
        audio.setGain(preferences.voiceGain)
        do {
            try audio.startPlayback()
        } catch {
            return
        }
        if permissions.microphone {
            try? audio.startCapture()
        }
    }

    private func startMicForwarding() {
        micForwardTask?.cancel()
        micForwardTask = Task { [weak self] in
            guard let self else { return }
            for await frame in self.audio.micFrames {
                guard !Task.isCancelled else { break }
                self.liveSession?.sendAudio(frame)
            }
        }
    }

    private func closeLiveSession() {
        guard let session = liveSession else { return }
        liveSession = nil
        session.onEvent = nil
        session.close()
        assistantDraft = ""
        userDraft = ""
    }

    private func handleLiveEvent(_ event: AgentSessionEvent) {
        switch event {
        case .connecting:
            phase = .working
            statusShowsToolResult = false
            statusText = "Connecting to the voice model…"

        case .listening:
            phase = .listening
            if statusShowsToolResult {
                statusShowsToolResult = false
            } else {
                statusText = "Connected. Speak or type a goal."
            }

        case .working:
            phase = .working

        case .reconnecting:
            audio.flush()
            phase = .working
            statusShowsToolResult = false
            statusText = "Connection lost. Reconnecting…"

        case let .reconnected(resumed):
            phase = .listening
            statusText = resumed ? "Reconnected." : "Reconnected with a fresh conversation."

        case let .audio(pcm):
            if phase != .paused && phase != .takenOver {
                audio.play(pcm)
            }

        case let .userDraft(text):
            userDraft = text

        case let .assistantDraft(text):
            assistantDraft = text

        case let .transcriptLine(speaker, text):
            appendTranscript(speaker == .you ? "You: \(text)" : "Max: \(text)")
            if speaker == .you {
                userDraft = ""
            } else {
                assistantDraft = ""
            }

        case .interrupted:
            audio.flush()
            userDraft = ""
            assistantDraft = ""
            if phase != .takenOver && phase != .paused { phase = .listening }
            statusShowsToolResult = false
            statusText = "Interrupted."

        case .turnComplete:
            userDraft = ""
            assistantDraft = ""
            if phase != .paused && phase != .takenOver {
                phase = .listening
                statusShowsToolResult = false
                statusText = "Connected. Speak or type a goal."
            }

        case let .toolResult(result):
            lastResult = result
            statusShowsToolResult = true
            statusText = result.summary

        case let .usage(usage):
            totalUsage = totalUsage + usage

        case let .closed(reason, error):
            audio.stop()
            liveSession = nil
            userDraft = ""
            assistantDraft = ""
            phase = .idle
            statusShowsToolResult = false
            if error {
                statusText = reason ?? "Connection closed."
            } else if let reason, !reason.isEmpty {
                statusText = reason
            } else {
                statusText = "Session ended."
            }
        }
    }

    private func appendTranscript(_ line: String) {
        transcript.append(line)
        if transcript.count > 40 { transcript.removeFirst(transcript.count - 40) }
    }

    // MARK: Preferences

    private func persistPreferences() {
        if let data = try? JSONEncoder().encode(preferences) {
            UserDefaults.standard.set(data, forKey: preferencesKey)
        }
    }

    public func updatePreferences(_ change: (inout DesktopPreferences) -> Void) {
        var copy = preferences
        change(&copy)
        preferences = copy.normalized()
        audio.setGain(preferences.voiceGain)
        refreshCapabilities()
    }

    public func setStopShortcut(_ shortcut: HotKeyShortcut) {
        stopShortcut = shortcut
        if let data = try? JSONEncoder().encode(shortcut) {
            UserDefaults.standard.set(data, forKey: stopShortcutKey)
        }
        installHotKey()
    }

    private func installHotKey() {
        hotKey.register(stopShortcut) { [weak self] in
            Task { @MainActor in self?.stop() }
        }
    }

    // MARK: Permissions

    public func refreshPermissions() {
        permissions = permissionCenter.snapshot()
        refreshCapabilities()
    }

    private func refreshCapabilities() {
        capabilities = CapabilityMatrix.evaluate(
            permissions: permissions,
            modelConfigured: modelConfigured,
            playwrightHelperAvailable: playwrightHelperAvailable,
            controlMode: preferences.controlMode
        )
    }

    public func requestAccessibility() {
        _ = permissionCenter.requestAccessibility(prompt: true)
        refreshPermissions()
        statusText = "Accessibility is \(permissions.accessibility ? "on" : "still off"). Enable Max in System Settings if prompted."
    }

    public func requestScreenRecording() {
        _ = permissionCenter.requestScreenRecording()
        refreshPermissions()
        statusText = "Screen Recording is \(permissions.screenRecording ? "on" : "still off")."
    }

    public func requestMicrophone() {
        Task { [weak self] in
            guard let self else { return }
            _ = await self.permissionCenter.requestMicrophone()
            await MainActor.run {
                self.refreshPermissions()
                if self.permissions.microphone, self.liveSession != nil {
                    try? self.audio.startCapture()
                }
                self.statusText = "Microphone is \(self.permissions.microphone ? "on" : "still off")."
            }
        }
    }

    public func openPermissionSettings(_ permission: String) {
        permissionCenter.openSystemSettings(permission: permission)
    }

    // MARK: Local controls

    public func submitTypedGoal() {
        let trimmed = goalText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        guard modelConfigured else {
            statusText = "Add your voice service API key in Settings, then send the goal again."
            return
        }
        if let session = liveSession {
            goalText = ""
            let wasSuspended = phase == .paused || phase == .takenOver
            if phase == .takenOver {
                self.session.resumeAfterTakeover()
            } else if phase == .paused {
                self.session.startListening()
            }
            if wasSuspended {
                audio.setGain(preferences.voiceGain)
                try? audio.startPlayback()
                if permissions.microphone {
                    try? audio.startCapture()
                }
            }
            session.send(trimmed)
            return
        }
        guard let backend = makeBackend(), let registry else {
            statusText = "Model tools are unavailable."
            return
        }
        goalText = ""
        let session = LiveSession(backend: backend, registry: registry)
        session.onEvent = { [weak self] event in self?.handleLiveEvent(event) }
        liveSession = session
        startAudioForSession()
        Task { [weak session] in
            guard let session else { return }
            do {
                try await session.start(firstMessage: trimmed)
            } catch {
                // The session already reported the failure through `.closed`.
            }
        }
    }

    public func pause() {
        session.pause()
        liveSession?.pause()
        audio.flush()
        audio.stopCapture()
        overlay.dismiss()
        phase = .paused
        statusText = "Paused. Holds and pending callbacks were released."
    }

    public func takeOver() {
        _ = session.takeOver()
        liveSession?.takeOver()
        audio.flush()
        audio.stopCapture()
        broker.invalidateAll()
        overlay.dismiss()
        highlightTask?.cancel()
        highlightTask = nil
        isHighlighting = false
        phase = .takenOver
        statusText = "You have control. Max stopped work and approvals. Return when ready for a fresh look."
    }

    public func resumeAfterTakeover() {
        session.resumeAfterTakeover()
        refreshPermissions()
        if let liveSession {
            liveSession.resumeAfterTakeover()
            if permissions.microphone {
                try? audio.startCapture()
            }
        }
        phase = .listening
        statusText = "Ready again. Max will observe afresh before acting."
    }

    /// Local Stop: works without network or model and always cancels capture, overlay and holds.
    public func stop() {
        highlightTask?.cancel()
        highlightTask = nil
        isHighlighting = false
        overlay.dismiss()
        broker.invalidateAll()
        closeLiveSession()
        audio.stop()
        let report = session.stop()
        phase = .idle
        statusText = report.summary
        appendTranscript("Stopped.")
    }

    public func endSession() {
        let report = session.end()
        closeLiveSession()
        audio.stop()
        broker.invalidateAll()
        overlay.dismiss()
        phase = .idle
        statusText = report.summary
    }

    // MARK: Read-only Finder highlight

    public func highlightFinder() {
        let query = finderQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else {
            statusText = "Type the name of a Finder item to highlight."
            return
        }
        highlightTask?.cancel()
        isHighlighting = true
        statusText = "Looking for “\(query)” in Finder…"
        highlightTask = Task { [weak self] in
            guard let self else { return }
            let result = await self.finderHighlight.highlight(query: query)
            await MainActor.run {
                guard !Task.isCancelled else { return }
                self.isHighlighting = false
                self.lastResult = result
                self.statusText = result.summary
                self.appendTranscript("Max: \(result.summary)")
            }
        }
    }

    // MARK: Tool handlers

    public func inspectFocusedWindow() async -> ToolResult {
        guard AXIsProcessTrusted() else {
            return .blocked("Accessibility access is off. Enable it in Settings to inspect a window.", reason: "accessibility_denied")
        }
        do {
            let observation = try await observer.observe(.focusedWindow)
            let lines = observation.compactLines()
            return ToolResult(
                status: .done,
                summary: observation.secure
                    ? "This is a protected screen; contents are withheld."
                    : "Read \(observation.window?.title ?? "the focused window") (\(observation.elements.count) elements).",
                data: .object([
                    "observation_id": .string(observation.id.rawValue),
                    "generation": .number(Double(observation.generation.rawValue)),
                    "window_ref": .string(observation.window?.ref.rawValue ?? ""),
                    "bundle_id": .string(observation.window?.bundleID ?? ""),
                    "secure": .bool(observation.secure),
                    "truncated": .bool(observation.truncated),
                ]),
                screenAfter: lines
            )
        } catch {
            return .failed("Could not read the focused window: \(error).", reason: "observation_failed")
        }
    }

    public func annotateCurrentWindow(targetLabel: String, hint: String) async -> ToolResult {
        guard AXIsProcessTrusted() else {
            return .blocked("Accessibility access is off. Enable it in Settings to highlight.", reason: "accessibility_denied")
        }
        guard !targetLabel.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return .failed("Name the element to highlight.", reason: "empty_target")
        }
        do {
            let observation = try await observer.observe(.focusedWindow)
            let result = try ElementIndex(observation).resolve(TargetQuery(label: targetLabel))
            overlay.show(
                HighlightGeometry(targetRect: result.element.bounds, label: hint.isEmpty ? result.element.displayLabel : hint),
                style: .outlineOnly
            )
            return .done("Highlighted \(result.element.displayLabel). Nothing was clicked or changed.", data: .object([
                "read_only": true,
                "element": .string(result.element.displayLabel),
            ]))
        } catch let error as ElementResolutionError {
            switch error {
            case .ambiguous:
                return .failed("More than one element matches “\(targetLabel)”. Be more specific.", reason: "ambiguous")
            default:
                return .failed("No element matches “\(targetLabel)” in the focused window.", reason: "not_found")
            }
        } catch {
            return .failed("Could not observe the focused window.", reason: "observation_failed")
        }
    }

    public func record(_ result: ToolResult) {
        lastResult = result
        statusText = result.summary
        appendTranscript("Max: \(result.summary)")
    }

    public func localStopResult() -> ToolResult {
        let summary = "Stopped locally."
        stop()
        return ToolResult(status: .done, summary: summary, data: .object(["stopped_locally": true]))
    }

    public func currentStatusResult() -> ToolResult {
        ToolResult(
            status: .done,
            summary: statusText,
            data: .object([
                "phase": .string(phase.rawValue),
                "control_mode": .string(preferences.controlMode.rawValue),
                "pending_confirmations": .number(Double(broker.pendingCount())),
                "capabilities": .object(Dictionary(uniqueKeysWithValues: capabilities.summaryLines().map { line in
                    let parts = line.split(separator: ":", maxSplits: 1).map(String.init)
                    return (parts.first ?? line, .string(parts.last?.trimmingCharacters(in: .whitespaces) ?? ""))
                })),
            ])
        )
    }
}
