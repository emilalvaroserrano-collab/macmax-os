import Foundation

// MARK: - Identifiers

/// Identifiers encode as plain JSON strings so wire fixtures stay readable.
public struct TaskID: RawRepresentable, Codable, Hashable, Sendable, ExpressibleByStringLiteral {
    public let rawValue: String
    public init(rawValue: String) { self.rawValue = rawValue }
    public init(_ rawValue: String) { self.rawValue = rawValue }
    public init(stringLiteral value: String) { self.rawValue = value }
    public init(from decoder: Decoder) throws { rawValue = try decoder.singleValueContainer().decode(String.self) }
    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
}

public struct ActionID: RawRepresentable, Codable, Hashable, Sendable {
    public let rawValue: String
    public init(rawValue: String) { self.rawValue = rawValue }
    public init(_ rawValue: String) { self.rawValue = rawValue }
    public init(from decoder: Decoder) throws { rawValue = try decoder.singleValueContainer().decode(String.self) }
    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
}

public struct ObservationID: RawRepresentable, Codable, Hashable, Sendable {
    public let rawValue: String
    public init(rawValue: String) { self.rawValue = rawValue }
    public init(_ rawValue: String) { self.rawValue = rawValue }
    public init(from decoder: Decoder) throws { rawValue = try decoder.singleValueContainer().decode(String.self) }
    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
}

public struct WindowRef: RawRepresentable, Codable, Hashable, Sendable {
    public let rawValue: String
    public init(rawValue: String) { self.rawValue = rawValue }
    public init(_ rawValue: String) { self.rawValue = rawValue }
    public init(from decoder: Decoder) throws { rawValue = try decoder.singleValueContainer().decode(String.self) }
    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
}

public struct TargetRef: RawRepresentable, Codable, Hashable, Sendable {
    public let rawValue: String
    public init(rawValue: String) { self.rawValue = rawValue }
    public init(_ rawValue: String) { self.rawValue = rawValue }
    public init(from decoder: Decoder) throws { rawValue = try decoder.singleValueContainer().decode(String.self) }
    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
}

public struct BrowserContextID: RawRepresentable, Codable, Hashable, Sendable {
    public let rawValue: String
    public init(rawValue: String) { self.rawValue = rawValue }
    public init(_ rawValue: String) { self.rawValue = rawValue }
    public init(from decoder: Decoder) throws { rawValue = try decoder.singleValueContainer().decode(String.self) }
    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
}

public struct TabRef: RawRepresentable, Codable, Hashable, Sendable {
    public let rawValue: String
    public init(rawValue: String) { self.rawValue = rawValue }
    public init(_ rawValue: String) { self.rawValue = rawValue }
    public init(from decoder: Decoder) throws { rawValue = try decoder.singleValueContainer().decode(String.self) }
    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
}

public struct FrameRef: RawRepresentable, Codable, Hashable, Sendable {
    public let rawValue: String
    public init(rawValue: String) { self.rawValue = rawValue }
    public init(_ rawValue: String) { self.rawValue = rawValue }
    public init(from decoder: Decoder) throws { rawValue = try decoder.singleValueContainer().decode(String.self) }
    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
}

public struct DocumentID: RawRepresentable, Codable, Hashable, Sendable {
    public let rawValue: String
    public init(rawValue: String) { self.rawValue = rawValue }
    public init(_ rawValue: String) { self.rawValue = rawValue }
    public init(from decoder: Decoder) throws { rawValue = try decoder.singleValueContainer().decode(String.self) }
    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
}

public struct ConfirmationID: RawRepresentable, Codable, Hashable, Sendable {
    public let rawValue: String
    public init(rawValue: String) { self.rawValue = rawValue }
    public init(_ rawValue: String) { self.rawValue = rawValue }
    public init(from decoder: Decoder) throws { rawValue = try decoder.singleValueContainer().decode(String.self) }
    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
}

public struct Revision: RawRepresentable, Codable, Hashable, Sendable, Comparable {
    public let rawValue: Int
    public init(rawValue: Int) { self.rawValue = rawValue }
    public init(_ rawValue: Int) { self.rawValue = rawValue }
    public init(from decoder: Decoder) throws { rawValue = try decoder.singleValueContainer().decode(Int.self) }
    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
    public func next() -> Revision { Revision(rawValue + 1) }
    public static func < (lhs: Revision, rhs: Revision) -> Bool { lhs.rawValue < rhs.rawValue }
}

public struct Generation: RawRepresentable, Codable, Hashable, Sendable, Comparable {
    public let rawValue: Int
    public init(rawValue: Int) { self.rawValue = rawValue }
    public init(_ rawValue: Int) { self.rawValue = rawValue }
    public init(from decoder: Decoder) throws { rawValue = try decoder.singleValueContainer().decode(Int.self) }
    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
    public func next() -> Generation { Generation(rawValue + 1) }
    public static func < (lhs: Generation, rhs: Generation) -> Bool { lhs.rawValue < rhs.rawValue }
}

// MARK: - Tool call and result

public struct ToolCall: Codable, Equatable, Sendable {
    public let id: String
    public let name: String
    public let args: JSONValue

    public init(id: String, name: String, args: JSONValue = .object([:])) {
        self.id = id
        self.name = name
        self.args = args
    }
}

/// Wire statuses preserved from the Android agent. Never add new status strings.
public enum ToolStatus: String, Codable, Equatable, Sendable, CaseIterable {
    case done
    case needsConfirmation = "needs_confirmation"
    case inProgress = "in_progress"
    case failed
    case cancelled
    case blocked
}

public struct ToolResult: Codable, Equatable, Sendable {
    public let status: ToolStatus
    public let summary: String
    public let data: JSONValue?
    public let screenAfter: String?
    public let now: String?

    enum CodingKeys: String, CodingKey {
        case status
        case summary
        case data
        case screenAfter = "screen_after"
        case now
    }

    public init(status: ToolStatus, summary: String, data: JSONValue? = nil, screenAfter: String? = nil, now: String? = nil) {
        self.status = status
        self.summary = summary
        self.data = data
        self.screenAfter = screenAfter
        self.now = now
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(status, forKey: .status)
        try container.encode(summary, forKey: .summary)
        try container.encodeIfPresent(data, forKey: .data)
        try container.encodeIfPresent(screenAfter, forKey: .screenAfter)
        try container.encodeIfPresent(now, forKey: .now)
    }

    public static func done(_ summary: String, data: JSONValue? = nil, screenAfter: String? = nil) -> ToolResult {
        ToolResult(status: .done, summary: summary, data: data, screenAfter: screenAfter)
    }

    public static func failed(_ summary: String, reason: String, data: JSONValue? = nil) -> ToolResult {
        var merged: [String: JSONValue] = ["reason": .string(reason)]
        if case let .object(extra)? = data { merged.merge(extra) { _, new in new } }
        return ToolResult(status: .failed, summary: summary, data: .object(merged))
    }

    public static func blocked(_ summary: String, reason: String = "blocked", data: JSONValue? = nil) -> ToolResult {
        var merged: [String: JSONValue] = ["reason": .string(reason)]
        if case let .object(extra)? = data { merged.merge(extra) { _, new in new } }
        return ToolResult(status: .blocked, summary: summary, data: .object(merged))
    }

    public static func cancelled(_ summary: String, data: JSONValue? = nil) -> ToolResult {
        ToolResult(status: .cancelled, summary: summary, data: data)
    }

    public static func inProgress(_ summary: String, data: JSONValue? = nil) -> ToolResult {
        ToolResult(status: .inProgress, summary: summary, data: data)
    }

    public static func needsConfirmation(
        _ summary: String,
        confirmationID: ConfirmationID,
        question: String,
        data: JSONValue? = nil
    ) -> ToolResult {
        var merged: [String: JSONValue] = ["confirmation_id": .string(confirmationID.rawValue), "question": .string(question)]
        if case let .object(extra)? = data { merged.merge(extra) { _, new in new } }
        return ToolResult(status: .needsConfirmation, summary: summary, data: .object(merged))
    }

    /// An effect may have happened. Report it as failed with an explicit reason; never as done.
    public static func uncertain(_ summary: String, reason: String) -> ToolResult {
        ToolResult(
            status: .failed,
            summary: summary,
            data: .object(["reason": .string(reason), "uncertain": true, "reconcile": true])
        )
    }

    public var reason: String? {
        data?["reason"]?.stringValue
    }

    /// True only for an explicit, unambiguous done result.
    public var isVerifiedSuccess: Bool {
        guard status == .done else { return false }
        if data?["uncertain"]?.boolValue == true { return false }
        if let reason = reason, reason.contains("unknown") || reason.contains("unverified") { return false }
        return true
    }
}
