import Foundation

public struct Usage: Codable, Equatable, Sendable {
    public var audioInTokens: Int64
    public var audioOutTokens: Int64
    public var videoInTokens: Int64
    public var textInTokens: Int64
    public var textOutTokens: Int64

    public init(
        audioInTokens: Int64 = 0,
        audioOutTokens: Int64 = 0,
        videoInTokens: Int64 = 0,
        textInTokens: Int64 = 0,
        textOutTokens: Int64 = 0
    ) {
        self.audioInTokens = audioInTokens
        self.audioOutTokens = audioOutTokens
        self.videoInTokens = videoInTokens
        self.textInTokens = textInTokens
        self.textOutTokens = textOutTokens
    }

    public static func + (lhs: Usage, rhs: Usage) -> Usage {
        Usage(
            audioInTokens: lhs.audioInTokens + rhs.audioInTokens,
            audioOutTokens: lhs.audioOutTokens + rhs.audioOutTokens,
            videoInTokens: lhs.videoInTokens + rhs.videoInTokens,
            textInTokens: lhs.textInTokens + rhs.textInTokens,
            textOutTokens: lhs.textOutTokens + rhs.textOutTokens
        )
    }

    public var totalTokens: Int64 {
        audioInTokens + audioOutTokens + videoInTokens + textInTokens + textOutTokens
    }
}

/// Transport-independent events from the voice model. Mirrors the Android LiveEvent set.
public enum LiveEvent: Equatable, Sendable {
    /// 24 kHz mono PCM16 model speech.
    case audioChunk(Data)
    case inputTranscript(String)
    case outputTranscript(String)
    case interrupted
    case turnComplete
    case toolCalls([ToolCall])
    case toolCancelled([String])
    case usageUpdate(Usage)
    case reconnecting
    /// `resumed` is false when the server forgot the conversation and a fresh one was started.
    case reconnected(resumed: Bool)
    case closed(reason: String?, error: Bool)
}

/// Swappable transport (Gemini Live WebSocket or a local text brain). The method set is frozen
/// in M0.1; `GeminiLiveTransport` is the live implementation and tests use small fakes.
public protocol LiveBackend: AnyObject, Sendable {
    /// Events arrive on this stream until `close()`.
    var events: AsyncStream<LiveEvent> { get }

    /// Returns once the model is ready; throws if it cannot be reached.
    func connect() async throws

    /// 16 kHz mono PCM16.
    func sendAudio(_ pcm: Data)
    func sendText(_ text: String, turnComplete: Bool)
    func sendImage(_ jpeg: Data)
    func sendToolResponse(id: String, name: String, response: JSONValue)

    /// Network came back: retry immediately instead of waiting out the backoff.
    func retryNow()
    func close()
}

public extension LiveBackend {
    func sendText(_ text: String) {
        sendText(text, turnComplete: true)
    }

    func retryNow() {}
}
