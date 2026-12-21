import Foundation

/// Built-in voices for the live model. Provider IDs mirror the Android `Voice` catalog.
public struct DesktopVoice: Equatable, Hashable, Sendable {
    public let name: String
    public let providerVoiceId: String
    public let backupVoiceId: String
    public let vibe: String

    public init(name: String, providerVoiceId: String, backupVoiceId: String, vibe: String) {
        self.name = name
        self.providerVoiceId = providerVoiceId
        self.backupVoiceId = backupVoiceId
        self.vibe = vibe
    }

    public static let zeus = DesktopVoice(name: "Zeus", providerVoiceId: "Algenib", backupVoiceId: "Charon", vibe: "Deep & grounded")
    public static let achilles = DesktopVoice(name: "Achilles", providerVoiceId: "Fenrir", backupVoiceId: "Puck", vibe: "Upbeat & quick")
    public static let morpheus = DesktopVoice(name: "Morpheus", providerVoiceId: "Enceladus", backupVoiceId: "Umbriel", vibe: "Calm & breathy")
    public static let kiara = DesktopVoice(name: "Kiara", providerVoiceId: "Leda", backupVoiceId: "Zephyr", vibe: "Bright & playful")
    public static let sapphire = DesktopVoice(name: "Sapphire", providerVoiceId: "Sulafat", backupVoiceId: "Despina", vibe: "Smooth & warm")

    public static let all: [DesktopVoice] = [.zeus, .achilles, .morpheus, .kiara, .sapphire]
    public static let defaultVoice: DesktopVoice = .kiara
    public static let fallbackVoiceId = "Fola"

    public var providerVoiceIds: [String] {
        [providerVoiceId, backupVoiceId, Self.fallbackVoiceId]
    }

    public static func named(_ name: String?) -> DesktopVoice {
        guard let name, !name.isEmpty else { return defaultVoice }
        return all.first { $0.name.caseInsensitiveCompare(name) == .orderedSame } ?? defaultVoice
    }
}

public struct LiveConfig: Equatable, Sendable {
    public static let defaultModel = "models/gemini-live-1"

    public var model: String
    /// Tried in order until the model accepts one.
    public var voices: [String]
    /// MINIMAL on purpose: with LOW or HIGH, Live 1 moved tool calls to the background and
    /// never sent them in Android tests. Long reasoning belongs to the Operator.
    public var thinkingLevel: String?
    public var googleSearch: Bool
    public var systemInstruction: String
    public var functionDeclarations: [ToolSchema]
    /// A saved resumption handle: the model keeps its own context if it is still valid.
    public var resumeHandle: String?

    public init(
        model: String = LiveConfig.defaultModel,
        voices: [String] = DesktopVoice.defaultVoice.providerVoiceIds,
        thinkingLevel: String? = "MINIMAL",
        googleSearch: Bool = true,
        systemInstruction: String,
        functionDeclarations: [ToolSchema] = [],
        resumeHandle: String? = nil
    ) {
        self.model = model
        self.voices = voices
        self.thinkingLevel = thinkingLevel
        self.googleSearch = googleSearch
        self.systemInstruction = systemInstruction
        self.functionDeclarations = functionDeclarations
        self.resumeHandle = resumeHandle
    }
}

/// One decoded server frame. Several fields can be present at once.
public struct ServerFrame: Equatable, Sendable {
    public let setupComplete: Bool
    public let events: [LiveEvent]
    public let goAway: Bool
    public let newHandle: String?

    public init(setupComplete: Bool = false, events: [LiveEvent] = [], goAway: Bool = false, newHandle: String? = nil) {
        self.setupComplete = setupComplete
        self.events = events
        self.goAway = goAway
        self.newHandle = newHandle
    }
}

/// BidiGenerateContent JSON, mirroring Android `WireCodec` and checked against `docs/wire/`.
public enum LiveWireCodec {
    private static let decoder = JSONDecoder()

    public static func setup(
        _ config: LiveConfig,
        handle: String? = nil,
        voice: String? = nil
    ) -> String {
        let resolvedVoice = voice ?? config.voices.first ?? DesktopVoice.fallbackVoiceId
        var generationConfig: [String: Any] = [
            "responseModalities": ["AUDIO"],
            "mediaResolution": "MEDIA_RESOLUTION_MEDIUM",
            "speechConfig": [
                "voiceConfig": [
                    "prebuiltVoiceConfig": ["voiceName": resolvedVoice],
                ],
            ],
        ]
        if let level = config.thinkingLevel {
            generationConfig["thinkingConfig"] = ["thinkingLevel": level]
        }

        var tools: [[String: Any]] = []
        if config.googleSearch {
            tools.append(["googleSearch": [:]])
        }
        let declarations: [[String: Any]] = config.functionDeclarations.map { schema in
            [
                "name": schema.name,
                "description": schema.description,
                "behavior": "BLOCKING",
                "parameters": plain(schema.parameters),
            ]
        }
        tools.append(["functionDeclarations": declarations])

        var sessionResumption: [String: Any] = [:]
        if let handle, !handle.isEmpty {
            sessionResumption["handle"] = handle
        }

        let setup: [String: Any] = [
            "setup": [
                "model": config.model,
                "generationConfig": generationConfig,
                "systemInstruction": ["parts": [["text": config.systemInstruction]]],
                "tools": tools,
                "contextWindowCompression": [
                    "triggerTokens": 104_857,
                    "slidingWindow": ["targetTokens": 52_428],
                ],
                "sessionResumption": sessionResumption,
                "inputAudioTranscription": [:],
                "outputAudioTranscription": [:],
            ],
        ]
        return encode(setup)
    }

    /// Model, voice, thinking level and tool names of a setup frame, read back from the frame itself.
    public static func describeSetup(_ frame: String) -> String {
        guard let root = decodeObject(frame),
              let setup = object(root["setup"]),
              let generation = object(setup["generationConfig"]),
              let model = string(setup["model"])
        else { return "setup: none" }
        let voice = object(object(object(generation["speechConfig"])?["voiceConfig"])?["prebuiltVoiceConfig"])?["voiceName"]
        let thinking = object(generation["thinkingConfig"])?["thinkingLevel"]
        let names = toolNames(frame)
        return "setup model=\(model) voice=\(string(voice) ?? "nil") thinking=\(string(thinking) ?? "nil") tools=\(names.count) \(names)"
    }

    public static func toolNames(_ setupFrame: String) -> [String] {
        guard let root = decodeObject(setupFrame),
              let setup = object(root["setup"]),
              let tools = array(setup["tools"])
        else { return [] }
        return tools.flatMap { tool -> [String] in
            guard let declarations = array(object(tool)?["functionDeclarations"]) else { return [] }
            return declarations.compactMap { declaration in
                string(object(declaration)?["name"])
            }
        }
    }

    public static func audio(_ pcm: Data) -> String {
        realtime("audio", mime: "audio/pcm;rate=16000", bytes: pcm)
    }

    public static func image(_ jpeg: Data) -> String {
        realtime("video", mime: "image/jpeg", bytes: jpeg)
    }

    private static func realtime(_ field: String, mime: String, bytes: Data) -> String {
        let frame: [String: Any] = [
            "realtimeInput": [
                field: [
                    "mimeType": mime,
                    "data": bytes.base64EncodedString(),
                ],
            ],
        ]
        return encode(frame)
    }

    public static func text(_ text: String, turnComplete: Bool = true) -> String {
        let frame: [String: Any] = [
            "clientContent": [
                "turns": [
                    [
                        "role": "user",
                        "parts": [["text": text]],
                    ],
                ],
                "turnComplete": turnComplete,
            ],
        ]
        return encode(frame)
    }

    public static func toolResponse(id: String, name: String, response: JSONValue) -> String {
        let frame: [String: Any] = [
            "toolResponse": [
                "functionResponses": [
                    [
                        "id": id,
                        "name": name,
                        "response": plain(response),
                    ],
                ],
            ],
        ]
        return encode(frame)
    }

    public static func parse(_ frame: String) -> ServerFrame? {
        guard let root = decodeObject(frame) else { return nil }
        var events: [LiveEvent] = []

        if let serverContent = object(root["serverContent"]) {
            if flag(serverContent["interrupted"]) {
                events.append(.interrupted)
            }
            if let text = string(object(serverContent["inputTranscription"])?["text"]) {
                events.append(.inputTranscript(text))
            }
            if let parts = array(object(serverContent["modelTurn"])?["parts"]) {
                for part in parts {
                    guard let inlineData = object(object(part)?["inlineData"]) else { continue }
                    if let mime = string(inlineData["mimeType"]), !mime.hasPrefix("audio/") {
                        continue
                    }
                    if let encoded = string(inlineData["data"]),
                       let pcm = Data(base64Encoded: encoded) {
                        events.append(.audioChunk(pcm))
                    }
                }
            }
            if let text = string(object(serverContent["outputTranscription"])?["text"]) {
                events.append(.outputTranscript(text))
            }
            if flag(serverContent["turnComplete"]) {
                events.append(.turnComplete)
            }
        }

        if let calls = array(object(root["toolCall"])?["functionCalls"]) {
            let parsed: [ToolCall] = calls.compactMap { entry in
                guard let call = object(entry), let name = string(call["name"]) else { return nil }
                let id = string(call["id"]) ?? ""
                let args = call["args"] ?? .object([:])
                return ToolCall(id: id, name: name, args: args)
            }
            if !parsed.isEmpty {
                events.append(.toolCalls(parsed))
            }
        }

        if let ids = array(object(root["toolCallCancellation"])?["ids"]) {
            let parsed = ids.compactMap(string)
            events.append(.toolCancelled(parsed))
        }

        if let usage = object(root["usageMetadata"]) {
            events.append(.usageUpdate(parseUsage(usage)))
        }

        var newHandle: String?
        if let update = object(root["sessionResumptionUpdate"]), flag(update["resumable"]) {
            let handle = string(update["newHandle"])
            if let handle, !handle.isEmpty { newHandle = handle }
        }

        return ServerFrame(
            setupComplete: root["setupComplete"] != nil,
            events: events,
            goAway: root["goAway"] != nil,
            newHandle: newHandle
        )
    }

    private static func parseUsage(_ usage: [String: JSONValue]) -> Usage {
        func count(_ field: String, _ modality: String) -> Int64 {
            guard let entries = array(usage[field]) else { return 0 }
            return entries.reduce(into: Int64(0)) { total, entry in
                guard let object = object(entry), string(object["modality"]) == modality else { return }
                if case let .number(value)? = object["tokenCount"] {
                    total += Int64(value)
                }
            }
        }
        let thoughts: Int64
        if case let .number(value)? = usage["thoughtsTokenCount"] {
            thoughts = Int64(value)
        } else {
            thoughts = 0
        }
        return Usage(
            audioInTokens: count("promptTokensDetails", "AUDIO"),
            audioOutTokens: count("responseTokensDetails", "AUDIO"),
            videoInTokens: count("promptTokensDetails", "VIDEO") + count("promptTokensDetails", "IMAGE"),
            textInTokens: count("promptTokensDetails", "TEXT"),
            textOutTokens: count("responseTokensDetails", "TEXT") + thoughts
        )
    }

    // MARK: JSON helpers

    private static func encode(_ object: [String: Any]) -> String {
        guard JSONSerialization.isValidJSONObject(object),
              let data = try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys]),
              let text = String(data: data, encoding: .utf8)
        else { return "{}" }
        return text
    }

    private static func decodeObject(_ text: String) -> [String: JSONValue]? {
        guard let data = text.data(using: .utf8),
              let value = try? decoder.decode(JSONValue.self, from: data),
              case let .object(object) = value
        else { return nil }
        return object
    }

    private static func plain(_ value: JSONValue) -> Any {
        switch value {
        case let .object(map):
            return map.mapValues(plain)
        case let .array(values):
            return values.map(plain)
        case let .string(value):
            return value
        case let .number(value):
            if value.rounded() == value && abs(value) < Double(Int.max) {
                return Int(value)
            }
            return value
        case let .bool(value):
            return value
        case .null:
            return NSNull()
        }
    }

    private static func object(_ value: JSONValue?) -> [String: JSONValue]? {
        guard case let .object(object)? = value else { return nil }
        return object
    }

    private static func array(_ value: JSONValue?) -> [JSONValue]? {
        guard case let .array(array)? = value else { return nil }
        return array
    }

    private static func string(_ value: JSONValue?) -> String? {
        guard case let .string(string)? = value else { return nil }
        return string
    }

    private static func flag(_ value: JSONValue?) -> Bool {
        guard case let .bool(flag)? = value else { return false }
        return flag
    }
}
