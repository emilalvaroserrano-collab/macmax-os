import Foundation

public enum ControlMode: String, Codable, Equatable, CaseIterable, Sendable {
    case showMe = "show_me"
    case doThis = "do_this"
    case workOnThis = "work_on_this"

    public var allowsPlanning: Bool { self == .workOnThis }
    public var allowsActuation: Bool { self != .showMe }
    public var label: String {
        switch self {
        case .showMe: return "Show me"
        case .doThis: return "Do this"
        case .workOnThis: return "Work on this"
        }
    }
}

public enum ThinkingLevel: String, Codable, Equatable, CaseIterable, Sendable {
    case quick
    case balanced
    case deep
}

public struct DesktopPreferences: Codable, Equatable, Sendable {
    public var controlMode: ControlMode
    public var thinkingLevel: ThinkingLevel
    public var voiceGain: Double
    public var voiceName: String?
    public var wakeWordEnabled: Bool
    public var hiddenApps: [String]
    public var actionTrailEnabled: Bool
    public var actionDelayMs: Int
    /// Nil keeps history until the user clears it.
    public var conversationRetentionDays: Int?
    public var customInstructions: String

    public init(
        controlMode: ControlMode = .showMe,
        thinkingLevel: ThinkingLevel = .balanced,
        voiceGain: Double = 1.0,
        voiceName: String? = nil,
        wakeWordEnabled: Bool = false,
        hiddenApps: [String] = [],
        actionTrailEnabled: Bool = true,
        actionDelayMs: Int = 0,
        conversationRetentionDays: Int? = nil,
        customInstructions: String = ""
    ) {
        self.controlMode = controlMode
        self.thinkingLevel = thinkingLevel
        self.voiceGain = voiceGain
        self.voiceName = voiceName
        self.wakeWordEnabled = wakeWordEnabled
        self.hiddenApps = hiddenApps
        self.actionTrailEnabled = actionTrailEnabled
        self.actionDelayMs = actionDelayMs
        self.conversationRetentionDays = conversationRetentionDays
        self.customInstructions = customInstructions
    }

    public func normalized() -> DesktopPreferences {
        var copy = self
        copy.voiceGain = min(max(copy.voiceGain, 0.0), 2.0)
        copy.actionDelayMs = min(max(copy.actionDelayMs, 0), 2_000)
        if let days = copy.conversationRetentionDays, days < 1 { copy.conversationRetentionDays = nil }
        copy.hiddenApps = copy.hiddenApps.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        return copy
    }
}
