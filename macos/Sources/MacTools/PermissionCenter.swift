import AgentCore
import AppKit
import ApplicationServices
import AVFoundation
import CoreGraphics
import Foundation

/// Readiness checks only. Requests happen exclusively from explicit user actions; Max never
/// opens System Settings or grants permissions on its own.
public final class PermissionCenter: @unchecked Sendable {
    public init() {}

    public func snapshot() -> PermissionSnapshot {
        PermissionSnapshot(
            accessibility: AXIsProcessTrusted(),
            screenRecording: CGPreflightScreenCaptureAccess(),
            microphone: AVCaptureDevice.authorizationStatus(for: .audio) == .authorized,
            automation: false
        )
    }

    /// Shows the system accessibility prompt when `prompt` is true.
    @discardableResult
    public func requestAccessibility(prompt: Bool) -> Bool {
        let options = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: prompt] as CFDictionary
        return AXIsProcessTrustedWithOptions(options)
    }

    @discardableResult
    public func requestScreenRecording() -> Bool {
        CGRequestScreenCaptureAccess()
    }

    public func requestMicrophone() async -> Bool {
        await withCheckedContinuation { continuation in
            AVCaptureDevice.requestAccess(for: .audio) { granted in
                continuation.resume(returning: granted)
            }
        }
    }

    public func openSystemSettings(permission: String) {
        let anchors: [String: String] = [
            "accessibility": "Privacy_Accessibility",
            "screenRecording": "Privacy_ScreenCapture",
            "microphone": "Privacy_Microphone",
            "automation": "Privacy_Automation",
        ]
        guard let anchor = anchors[permission],
              let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?\(anchor)")
        else { return }
        NSWorkspace.shared.open(url)
    }
}
