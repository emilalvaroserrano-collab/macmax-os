import Foundation

public struct PermissionSnapshot: Codable, Equatable, Sendable {
    public var accessibility: Bool
    public var screenRecording: Bool
    public var microphone: Bool
    public var automation: Bool

    public init(accessibility: Bool = false, screenRecording: Bool = false, microphone: Bool = false, automation: Bool = false) {
        self.accessibility = accessibility
        self.screenRecording = screenRecording
        self.microphone = microphone
        self.automation = automation
    }
}

public enum CapabilityFeature: String, Codable, Equatable, CaseIterable, Sendable {
    case textSession
    case voiceSession
    case observeAccessibility
    case captureScreen
    case guidanceHighlight
    case controlInputs
    case browserAutomation
}

public enum CapabilityState: Codable, Equatable, Sendable {
    case available
    case unavailable(reason: String)

    public var isAvailable: Bool {
        if case .available = self { return true }
        return false
    }

    public var reason: String? {
        if case let .unavailable(reason) = self { return reason }
        return nil
    }
}

public struct CapabilityMatrix: Codable, Equatable, Sendable {
    public let features: [String: CapabilityState]

    public init(features: [CapabilityFeature: CapabilityState], modelConfigured: Bool, permissions: PermissionSnapshot, controlMode: ControlMode) {
        var encoded: [String: CapabilityState] = [:]
        for (key, value) in features { encoded[key.rawValue] = value }
        self.features = encoded
        self.modelConfigured = modelConfigured
        self.permissions = permissions
        self.controlMode = controlMode
    }

    public let modelConfigured: Bool
    public let permissions: PermissionSnapshot
    public let controlMode: ControlMode

    public func state(_ feature: CapabilityFeature) -> CapabilityState {
        features[feature.rawValue] ?? .unavailable(reason: "Unknown capability")
    }

    public func isAvailable(_ feature: CapabilityFeature) -> Bool {
        state(feature).isAvailable
    }

    public var availableFeatures: [CapabilityFeature] {
        CapabilityFeature.allCases.filter(isAvailable)
    }

    public static func evaluate(
        permissions: PermissionSnapshot,
        modelConfigured: Bool,
        playwrightHelperAvailable: Bool,
        controlMode: ControlMode
    ) -> CapabilityMatrix {
        var features: [CapabilityFeature: CapabilityState] = [:]

        features[.textSession] = modelConfigured
            ? .available
            : .unavailable(reason: "No model connection configured.")

        if !modelConfigured {
            features[.voiceSession] = .unavailable(reason: "No model connection configured.")
        } else if !permissions.microphone {
            features[.voiceSession] = .unavailable(reason: "Microphone access is off.")
        } else {
            features[.voiceSession] = .available
        }

        features[.observeAccessibility] = permissions.accessibility
            ? .available
            : .unavailable(reason: "Accessibility access is off.")

        features[.captureScreen] = permissions.screenRecording
            ? .available
            : .unavailable(reason: "Screen Recording access is off.")

        if !permissions.accessibility {
            features[.guidanceHighlight] = .unavailable(reason: "Accessibility access is off.")
        } else {
            features[.guidanceHighlight] = .available
        }

        switch controlMode {
        case .showMe:
            features[.controlInputs] = .unavailable(reason: "Show me is guidance only.")
        case .doThis, .workOnThis:
            features[.controlInputs] = permissions.accessibility
                ? .available
                : .unavailable(reason: "Accessibility access is off.")
        }

        if !playwrightHelperAvailable {
            features[.browserAutomation] = .unavailable(reason: "Browser helper is not installed.")
        } else if !modelConfigured {
            features[.browserAutomation] = .unavailable(reason: "No model connection configured.")
        } else {
            features[.browserAutomation] = .available
        }

        return CapabilityMatrix(features: features, modelConfigured: modelConfigured, permissions: permissions, controlMode: controlMode)
    }

    public func summaryLines() -> [String] {
        CapabilityFeature.allCases.map { feature in
            switch state(feature) {
            case .available:
                return "\(feature.rawValue): available"
            case let .unavailable(reason):
                return "\(feature.rawValue): unavailable (\(reason))"
            }
        }
    }
}
