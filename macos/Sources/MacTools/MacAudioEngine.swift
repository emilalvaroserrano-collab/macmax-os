import AVFoundation
import AgentCore
import Foundation

public enum AudioEngineError: Error, LocalizedError, Equatable, Sendable {
    case microphoneDenied
    case noInputDevice
    case converterUnavailable

    public var errorDescription: String? {
        switch self {
        case .microphoneDenied: return "Microphone access is off."
        case .noInputDevice: return "No microphone is available."
        case .converterUnavailable: return "Could not prepare the microphone stream."
        }
    }
}

/// AVAudioEngine wiring for Max's live voice: 16 kHz mono PCM16 capture in 100 ms frames and
/// 24 kHz mono PCM16 playback. Barge-in flushes queued speech immediately.
public final class MacAudioEngine: @unchecked Sendable {
    public static let inputSampleRate: Double = 16_000
    public static let outputSampleRate: Double = 24_000
    private static let captureFrameCount = 1_600

    public let micFrames: AsyncStream<Data>
    private let micContinuation: AsyncStream<Data>.Continuation

    private let engine = AVAudioEngine()
    private let player = AVAudioPlayerNode()
    private let playbackFormat: AVAudioFormat
    private let targetCaptureFormat: AVAudioFormat

    private let lock = NSLock()
    private var playbackAttached = false
    private var captureTapInstalled = false
    private var pendingSamples: [Int16] = []
    private var gain: Double = 1.0
    private var scheduledFrames: Int64 = 0
    private var generation: Int = 0

    public init() {
        var continuation: AsyncStream<Data>.Continuation!
        self.micFrames = AsyncStream<Data>(bufferingPolicy: .bufferingNewest(32)) { continuation = $0 }
        self.micContinuation = continuation
        self.playbackFormat = AVAudioFormat(
            commonFormat: .pcmFormatFloat32,
            sampleRate: Self.outputSampleRate,
            channels: 1,
            interleaved: false
        )!
        self.targetCaptureFormat = AVAudioFormat(
            commonFormat: .pcmFormatFloat32,
            sampleRate: Self.inputSampleRate,
            channels: 1,
            interleaved: false
        )!
    }

    public func setGain(_ value: Double) {
        lock.lock()
        gain = min(max(value, 0), 2)
        lock.unlock()
    }

    public var playbackRemainingMs: Int {
        lock.lock()
        defer { lock.unlock() }
        return Int((Double(scheduledFrames) / Self.outputSampleRate * 1000).rounded())
    }

    /// Starts the engine and prepares the playback node. Safe to call repeatedly.
    public func startPlayback() throws {
        lock.lock()
        defer { lock.unlock() }
        try startPlaybackLocked()
    }

    private func startPlaybackLocked() throws {
        if !playbackAttached {
            engine.attach(player)
            engine.connect(player, to: engine.mainMixerNode, format: playbackFormat)
            playbackAttached = true
        }
        if !engine.isRunning {
            engine.prepare()
            try engine.start()
        }
        if !player.isPlaying {
            player.play()
        }
    }

    /// Installs the microphone tap and starts the engine. Requires authorized microphone access.
    public func startCapture() throws {
        guard AVCaptureDevice.authorizationStatus(for: .audio) == .authorized else {
            throw AudioEngineError.microphoneDenied
        }
        lock.lock()
        defer { lock.unlock() }
        try startPlaybackLocked()
        guard !captureTapInstalled else { return }

        let input = engine.inputNode
        let inputFormat = input.outputFormat(forBus: 0)
        guard inputFormat.sampleRate > 0, inputFormat.channelCount > 0 else {
            throw AudioEngineError.noInputDevice
        }
        try? input.setVoiceProcessingEnabled(true)
        guard let converter = AVAudioConverter(from: inputFormat, to: targetCaptureFormat) else {
            throw AudioEngineError.converterUnavailable
        }
        let target = targetCaptureFormat
        let inputSampleRate = inputFormat.sampleRate
        input.installTap(onBus: 0, bufferSize: 1_024, format: inputFormat) { [weak self] buffer, _ in
            self?.processCapture(buffer, converter: converter, target: target, inputSampleRate: inputSampleRate)
        }
        captureTapInstalled = true
    }

    public func stopCapture() {
        lock.lock()
        let installed = captureTapInstalled
        captureTapInstalled = false
        pendingSamples.removeAll(keepingCapacity: false)
        lock.unlock()
        if installed {
            engine.inputNode.removeTap(onBus: 0)
        }
    }

    public func play(_ pcm: Data) {
        let frameCount = pcm.count / 2
        guard frameCount > 0 else { return }
        guard let buffer = AVAudioPCMBuffer(
            pcmFormat: playbackFormat,
            frameCapacity: AVAudioFrameCount(frameCount)
        ) else { return }
        buffer.frameLength = AVAudioFrameCount(frameCount)
        guard let channel = buffer.floatChannelData?[0] else { return }

        lock.lock()
        let currentGain = gain
        do {
            try startPlaybackLocked()
        } catch {
            lock.unlock()
            return
        }
        generation += 1
        let playGeneration = generation
        scheduledFrames += Int64(frameCount)
        lock.unlock()

        pcm.withUnsafeBytes { raw in
            for index in 0..<frameCount {
                let low = UInt16(raw[index * 2])
                let high = UInt16(raw[index * 2 + 1]) << 8
                let sample = Int16(bitPattern: low | high)
                let scaled = Double(sample) / 32_768.0 * currentGain
                channel[index] = Float(min(max(scaled, -1.0), 1.0))
            }
        }

        player.scheduleBuffer(buffer, completionCallbackType: .dataPlayedBack) { [weak self] _ in
            self?.finishedFrames(Int64(frameCount), generation: playGeneration)
        }
    }

    private func finishedFrames(_ frames: Int64, generation playGeneration: Int) {
        lock.lock()
        if playGeneration == generation {
            scheduledFrames = max(0, scheduledFrames - frames)
        }
        lock.unlock()
    }

    /// Barge-in: drop every queued and currently playing buffer immediately.
    public func flush() {
        lock.lock()
        generation += 1
        scheduledFrames = 0
        let running = engine.isRunning
        lock.unlock()
        player.stop()
        if running {
            player.play()
        }
    }

    public func stop() {
        stopCapture()
        lock.lock()
        generation += 1
        scheduledFrames = 0
        lock.unlock()
        player.stop()
        if engine.isRunning {
            engine.stop()
        }
    }

    private func processCapture(
        _ buffer: AVAudioPCMBuffer,
        converter: AVAudioConverter,
        target: AVAudioFormat,
        inputSampleRate: Double
    ) {
        let ratio = Self.inputSampleRate / max(inputSampleRate, 1)
        let capacity = AVAudioFrameCount(Double(buffer.frameLength) * ratio) + 64
        guard let output = AVAudioPCMBuffer(pcmFormat: target, frameCapacity: capacity) else { return }
        var supplied = false
        var conversionError: NSError?
        let status = converter.convert(to: output, error: &conversionError) { _, inputStatus in
            if supplied {
                inputStatus.pointee = .noDataNow
                return nil
            }
            supplied = true
            inputStatus.pointee = .haveData
            return buffer
        }
        guard status != .error, output.frameLength > 0, let channel = output.floatChannelData?[0] else {
            return
        }
        let count = Int(output.frameLength)
        var samples = [Int16](repeating: 0, count: count)
        for index in 0..<count {
            let clamped = min(max(Double(channel[index]), -1.0), 1.0)
            samples[index] = Int16(clamped * 32_767.0)
        }

        lock.lock()
        pendingSamples.append(contentsOf: samples)
        var chunks: [Data] = []
        while pendingSamples.count >= Self.captureFrameCount {
            let frame = pendingSamples.prefix(Self.captureFrameCount)
            pendingSamples.removeFirst(Self.captureFrameCount)
            var data = Data(capacity: Self.captureFrameCount * 2)
            for sample in frame {
                let value = UInt16(bitPattern: sample).littleEndian
                withUnsafeBytes(of: value) { data.append(contentsOf: $0) }
            }
            chunks.append(data)
        }
        lock.unlock()
        for chunk in chunks {
            micContinuation.yield(chunk)
        }
    }
}
