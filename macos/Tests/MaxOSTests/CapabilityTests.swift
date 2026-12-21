import AgentCore
import Foundation

enum CapabilityTests {
    static let allOff = PermissionSnapshot()
    static let allOn = PermissionSnapshot(accessibility: true, screenRecording: true, microphone: true)

    static let tests: [TestDefinition] = [
        TestDefinition(name: "CapabilityTests.noModelDisablesSessions") { recorder in
            let matrix = CapabilityMatrix.evaluate(permissions: allOn, modelConfigured: false, playwrightHelperAvailable: true, controlMode: .doThis)
            recorder.check(!matrix.isAvailable(.textSession), "text session needs a model")
            recorder.check(!matrix.isAvailable(.voiceSession), "voice session needs a model")
            recorder.equal(matrix.state(.textSession).reason, "No model connection configured.", "reason is explicit")
            recorder.check(!matrix.isAvailable(.browserAutomation), "browser automation needs a model")
        },

        TestDefinition(name: "CapabilityTests.micAndAccessibilityGates") { recorder in
            let matrix = CapabilityMatrix.evaluate(permissions: allOff, modelConfigured: true, playwrightHelperAvailable: true, controlMode: .doThis)
            recorder.check(matrix.isAvailable(.textSession), "text works without mic")
            recorder.check(!matrix.isAvailable(.voiceSession), "voice needs mic")
            recorder.equal(matrix.state(.voiceSession).reason, "Microphone access is off.", "mic reason")
            recorder.check(!matrix.isAvailable(.observeAccessibility), "observation needs accessibility")
            recorder.check(!matrix.isAvailable(.captureScreen), "capture needs screen recording")
            recorder.check(!matrix.isAvailable(.guidanceHighlight), "highlight needs accessibility")
            recorder.check(!matrix.isAvailable(.controlInputs), "control needs accessibility")
        },

        TestDefinition(name: "CapabilityTests.showMeNeverControls") { recorder in
            let matrix = CapabilityMatrix.evaluate(permissions: allOn, modelConfigured: true, playwrightHelperAvailable: true, controlMode: .showMe)
            recorder.check(!matrix.isAvailable(.controlInputs), "Show me is guidance only")
            recorder.equal(matrix.state(.controlInputs).reason, "Show me is guidance only.", "reason")
            recorder.check(matrix.isAvailable(.guidanceHighlight), "highlight works in Show me")
            recorder.check(matrix.isAvailable(.observeAccessibility), "observation works in Show me")
        },

        TestDefinition(name: "CapabilityTests.browserHelperGate") { recorder in
            let missing = CapabilityMatrix.evaluate(permissions: allOn, modelConfigured: true, playwrightHelperAvailable: false, controlMode: .doThis)
            recorder.check(!missing.isAvailable(.browserAutomation), "browser needs the helper")
            recorder.equal(missing.state(.browserAutomation).reason, "Browser helper is not installed.", "helper reason")
            let present = CapabilityMatrix.evaluate(permissions: allOn, modelConfigured: true, playwrightHelperAvailable: true, controlMode: .doThis)
            recorder.check(present.isAvailable(.browserAutomation), "browser works with helper and model")
        },

        TestDefinition(name: "CapabilityTests.summaryCoversEveryFeature") { recorder in
            let matrix = CapabilityMatrix.evaluate(permissions: allOn, modelConfigured: true, playwrightHelperAvailable: true, controlMode: .workOnThis)
            let lines = matrix.summaryLines()
            recorder.equal(lines.count, CapabilityFeature.allCases.count, "one summary line per feature")
            for line in lines {
                recorder.check(line.contains(":"), "summary line is keyed: \(line)")
            }
        },
    ]
}
