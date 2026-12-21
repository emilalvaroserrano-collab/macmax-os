import AgentCore
import MacTools
import SwiftUI

struct PanelView: View {
    @ObservedObject var model: AppModel
    let openSettings: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            header
            permissionRow
            statusCard
            modePicker
            goalInput
            finderHighlight
            readOnlyActions
            transcriptView
            Spacer(minLength: 0)
            controls
        }
        .padding(16)
        .frame(minWidth: 380, minHeight: 440)
    }

    private var header: some View {
        HStack(spacing: 8) {
            Image(nsImage: BrandIcon.app)
                .resizable()
                .interpolation(.high)
                .frame(width: 24, height: 24)
                .accessibilityLabel("Max")
            VStack(alignment: .leading, spacing: 1) {
                Text("Max")
                    .font(.headline)
                Text(model.phase.rawValue.capitalized)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            Spacer()
            Button {
                openSettings()
            } label: {
                Label("Settings", systemImage: "gearshape")
                    .labelStyle(.iconOnly)
            }
            .buttonStyle(.borderless)
            .help("Settings")
        }
    }

    private var permissionRow: some View {
        HStack(spacing: 8) {
            permissionBadge("Accessibility", on: model.permissions.accessibility)
            permissionBadge("Screen Recording", on: model.permissions.screenRecording)
            permissionBadge("Mic", on: model.permissions.microphone)
            Spacer()
            Button("Refresh") { model.refreshPermissions() }
                .buttonStyle(.borderless)
                .font(.caption)
        }
    }

    private func permissionBadge(_ title: String, on: Bool) -> some View {
        HStack(spacing: 4) {
            Circle()
                .fill(on ? Color.green : Color.secondary.opacity(0.4))
                .frame(width: 7, height: 7)
            Text(title)
                .font(.caption2)
                .foregroundStyle(.secondary)
        }
    }

    private var statusCard: some View {
        Text(model.statusText)
            .font(.callout)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(10)
            .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 10))
    }

    private var modePicker: some View {
        VStack(alignment: .leading, spacing: 4) {
            Picker(
                "Mode",
                selection: Binding(
                    get: { model.preferences.controlMode },
                    set: { newMode in
                        model.updatePreferences { $0.controlMode = newMode }
                    }
                )
            ) {
                ForEach(ControlMode.allCases, id: \.self) { mode in
                    Text(mode.label).tag(mode)
                }
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            Text(modeHint)
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }

    private var modeHint: String {
        switch model.preferences.controlMode {
        case .showMe:
            return "Points and explains without changing content."
        case .doThis:
            return "Runs individual actions with approval holds. Batching is off."
        case .workOnThis:
            return "Runs bounded tasks with approval holds and verification."
        }
    }

    private var goalInput: some View {
        HStack(spacing: 8) {
            TextField("Ask Max to show or do something…", text: $model.goalText)
                .textFieldStyle(.roundedBorder)
                .onSubmit { model.submitTypedGoal() }
            Button("Send") { model.submitTypedGoal() }
                .disabled(model.goalText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
    }

    private var finderHighlight: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("Read-only Finder highlight")
                .font(.caption)
                .foregroundStyle(.secondary)
            HStack(spacing: 8) {
                TextField("Finder item name", text: $model.finderQuery)
                    .textFieldStyle(.roundedBorder)
                    .onSubmit { model.highlightFinder() }
                Button(model.isHighlighting ? "Looking…" : "Highlight") {
                    model.highlightFinder()
                }
                .disabled(model.isHighlighting)
            }
        }
    }

    private var readOnlyActions: some View {
        HStack(spacing: 8) {
            Button("Inspect focused window") {
                Task {
                    let result = await model.inspectFocusedWindow()
                    model.record(result)
                }
            }
            .disabled(!model.permissions.accessibility)

            Button("Highlight a control…") {
                Task {
                    let result = await model.annotateCurrentWindow(targetLabel: "Save", hint: "Save")
                    model.record(result)
                }
            }
            .disabled(!model.permissions.accessibility)
            .help("Highlights the first uniquely labeled control without clicking it.")
        }
        .font(.callout)
    }

    private var transcriptView: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 4) {
                ForEach(Array(model.transcript.enumerated()), id: \.offset) { _, line in
                    Text(line)
                        .font(.caption)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .textSelection(.enabled)
                }
                if !model.userDraft.isEmpty {
                    Text("You: \(model.userDraft)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                if !model.assistantDraft.isEmpty {
                    Text("Max: \(model.assistantDraft)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .padding(8)
        }
        .frame(minHeight: 80)
        .background(.quaternary.opacity(0.35), in: RoundedRectangle(cornerRadius: 10))
    }

    private var controls: some View {
        HStack(spacing: 8) {
            Button("Pause") { model.pause() }
            if model.phase == .takenOver {
                Button("Return control") { model.resumeAfterTakeover() }
            } else {
                Button("Take Over") { model.takeOver() }
            }
            Spacer()
            Button("Stop") { model.stop() }
                .buttonStyle(.borderedProminent)
                .tint(.red)
        }
    }
}

struct SettingsView: View {
    @ObservedObject var model: AppModel
    @State private var keyDraft: String = ""
    @State private var keyMessage: String?
    @State private var keyIsError = false

    var body: some View {
        Form {
            Section("Model connection") {
                HStack(spacing: 8) {
                    SecureField("Service API key", text: $keyDraft)
                        .textFieldStyle(.roundedBorder)
                        .onSubmit { saveKey() }
                    Button("Save") { saveKey() }
                        .disabled(keyDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
                HStack {
                    Label(
                        model.modelConfigured ? "Key stored in Keychain" : "No key configured",
                        systemImage: model.modelConfigured ? "key.fill" : "key"
                    )
                    .foregroundStyle(model.modelConfigured ? .primary : .secondary)
                    Spacer()
                    if model.modelConfigured {
                        Button("Remove") { removeKey() }
                    }
                }
                if let keyMessage {
                    Text(keyMessage)
                        .font(.caption)
                        .foregroundStyle(keyIsError ? .red : .secondary)
                }
                Text("Used only in the request header for the live voice model. Stored in the macOS Keychain, never in preferences or logs.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Section("Permissions") {
                permissionRow(
                    title: "Accessibility",
                    detail: "Reads windows and elements. Required for inspection and highlighting.",
                    granted: model.permissions.accessibility,
                    requestTitle: "Request",
                    request: { model.requestAccessibility() },
                    openSettings: { model.openPermissionSettings("accessibility") }
                )
                permissionRow(
                    title: "Screen Recording",
                    detail: "Captures the scoped window for visual reads. Off in this build.",
                    granted: model.permissions.screenRecording,
                    requestTitle: "Request",
                    request: { model.requestScreenRecording() },
                    openSettings: { model.openPermissionSettings("screenRecording") }
                )
                permissionRow(
                    title: "Microphone",
                    detail: "Used for live voice sessions. Typed goals work without it.",
                    granted: model.permissions.microphone,
                    requestTitle: "Request",
                    request: { model.requestMicrophone() },
                    openSettings: { model.openPermissionSettings("microphone") }
                )
                Button("Refresh status") { model.refreshPermissions() }
            }

            Section("Control") {
                Picker(
                    "Mode",
                    selection: Binding(
                        get: { model.preferences.controlMode },
                        set: { mode in model.updatePreferences { $0.controlMode = mode } }
                    )
                ) {
                    ForEach(ControlMode.allCases, id: \.self) { mode in
                        Text(mode.label).tag(mode)
                    }
                }
                Picker(
                    "Thinking",
                    selection: Binding(
                        get: { model.preferences.thinkingLevel },
                        set: { level in model.updatePreferences { $0.thinkingLevel = level } }
                    )
                ) {
                    ForEach(ThinkingLevel.allCases, id: \.self) { level in
                        Text(level.rawValue.capitalized).tag(level)
                    }
                }
                Toggle(
                    "Show action trail",
                    isOn: Binding(
                        get: { model.preferences.actionTrailEnabled },
                        set: { value in model.updatePreferences { $0.actionTrailEnabled = value } }
                    )
                )
                HStack {
                    Text("Action delay")
                    Slider(
                        value: Binding(
                            get: { Double(model.preferences.actionDelayMs) },
                            set: { value in model.updatePreferences { $0.actionDelayMs = Int(value) } }
                        ),
                        in: 0...2000,
                        step: 100
                    )
                    Text("\(model.preferences.actionDelayMs) ms")
                        .monospacedDigit()
                        .frame(width: 60, alignment: .trailing)
                }
            }

            Section("Voice") {
                Picker(
                    "Voice",
                    selection: Binding(
                        get: { model.preferences.voiceName ?? "" },
                        set: { value in
                            model.updatePreferences { prefs in
                                prefs.voiceName = value.isEmpty ? nil : value
                            }
                        }
                    )
                ) {
                    Text("Default (Kiara)").tag("")
                    ForEach(DesktopVoice.all, id: \.name) { voice in
                        Text(voice.name).tag(voice.name)
                    }
                }
                HStack {
                    Text("Gain")
                    Slider(
                        value: Binding(
                            get: { model.preferences.voiceGain },
                            set: { value in model.updatePreferences { $0.voiceGain = value } }
                        ),
                        in: 0...2,
                        step: 0.05
                    )
                    Text(String(format: "%.2f", model.preferences.voiceGain))
                        .monospacedDigit()
                        .frame(width: 44, alignment: .trailing)
                }
                Toggle(
                    "Wake word",
                    isOn: Binding(
                        get: { model.preferences.wakeWordEnabled },
                        set: { value in model.updatePreferences { $0.wakeWordEnabled = value } }
                    )
                )
            }

            Section("Privacy") {
                Picker(
                    "Conversation history",
                    selection: Binding(
                        get: { model.preferences.conversationRetentionDays ?? 0 },
                        set: { days in model.updatePreferences { $0.conversationRetentionDays = days == 0 ? nil : days } }
                    )
                ) {
                    Text("Keep until cleared").tag(0)
                    Text("1 day").tag(1)
                    Text("7 days").tag(7)
                    Text("30 days").tag(30)
                }
                TextField(
                    "Hidden apps (bundle IDs, comma separated)",
                    text: Binding(
                        get: { model.preferences.hiddenApps.joined(separator: ", ") },
                        set: { text in
                            model.updatePreferences { prefs in
                                prefs.hiddenApps = text.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
                            }
                        }
                    )
                )
                VStack(alignment: .leading, spacing: 4) {
                    Text("Custom instructions")
                    TextEditor(
                        text: Binding(
                            get: { model.preferences.customInstructions },
                            set: { text in model.updatePreferences { $0.customInstructions = text } }
                        )
                    )
                    .frame(minHeight: 70)
                    .overlay(
                        RoundedRectangle(cornerRadius: 6)
                            .stroke(.quaternary)
                    )
                }
            }

            Section("Controls") {
                HStack {
                    Text("Stop shortcut")
                    Spacer()
                    Text(model.stopShortcut.displayName)
                        .monospaced()
                }
            }

            Section("Capabilities in this build") {
                ForEach(model.capabilities.availableFeatures, id: \.self) { feature in
                    Label(feature.rawValue, systemImage: "checkmark.circle")
                        .font(.caption)
                }
                let unavailable = CapabilityFeature.allCases.filter { !model.capabilities.isAvailable($0) }
                ForEach(unavailable, id: \.self) { feature in
                    Label(
                        "\(feature.rawValue): \(model.capabilities.state(feature).reason ?? "unavailable")",
                        systemImage: "xmark.circle"
                    )
                    .font(.caption)
                    .foregroundStyle(.secondary)
                }
            }
        }
        .formStyle(.grouped)
        .padding(.vertical, 4)
    }

    private func saveKey() {
        if let error = model.saveModelKey(keyDraft) {
            keyMessage = error
            keyIsError = true
        } else {
            keyDraft = ""
            keyMessage = "Saved in Keychain."
            keyIsError = false
        }
    }

    private func removeKey() {
        model.clearModelKey()
        keyDraft = ""
        keyMessage = model.modelConfigured ? "Could not remove the key." : "Removed from Keychain."
        keyIsError = model.modelConfigured
    }

    private func permissionRow(
        title: String,
        detail: String,
        granted: Bool,
        requestTitle: String,
        request: @escaping () -> Void,
        openSettings: @escaping () -> Void
    ) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Label(title, systemImage: granted ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(granted ? .green : .secondary)
                Spacer()
                if !granted {
                    Button(requestTitle, action: request)
                    Button("Open Settings", action: openSettings)
                } else {
                    Text("On")
                        .foregroundStyle(.secondary)
                }
            }
            Text(detail)
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }
}
