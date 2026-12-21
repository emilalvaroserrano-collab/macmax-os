import AgentCore
import Foundation

enum AuthorizationTests {
    final class Clock: @unchecked Sendable {
        private let lock = NSLock()
        private var current: Date
        init(_ current: Date) { self.current = current }
        var now: Date {
            get {
                lock.lock()
                defer { lock.unlock() }
                return current
            }
            set {
                lock.lock()
                current = newValue
                lock.unlock()
            }
        }
        func advance(_ seconds: TimeInterval) { now = now.addingTimeInterval(seconds) }
    }

    static let start = Date(timeIntervalSince1970: 1_800_000_000)

    static func binding(
        _ kind: EffectKind = .externalSend,
        revision: Revision = Revision(1),
        digest: String = "digest-1",
        targets: [String] = ["Mail:new-message"]
    ) -> ConfirmationBinding {
        ConfirmationBinding(effectKind: kind, targets: targets, contentDigest: digest, revision: revision)
    }

    static let tests: [TestDefinition] = [
        TestDefinition(name: "AuthorizationTests.requiresEvidence") { recorder in
            let clock = Clock(start)
            let broker = AuthorizationBroker(clock: { clock.now })
            let task = TaskState(taskID: TaskID("task-1"))
            let confirmation = broker.request(binding(), question: "Send this email?")
            let decision = broker.consume(id: confirmation.id, task: task, binding: binding())
            recorder.equal(decision, .rejected(reason: "missing_confirmation"), "no evidence means no approval")
        },

        TestDefinition(name: "AuthorizationTests.approveTapIsOneUse") { recorder in
            let clock = Clock(start)
            let broker = AuthorizationBroker(clock: { clock.now })
            let task = TaskState(taskID: TaskID("task-1"))
            let confirmation = broker.request(binding(), question: "Send?")
            recorder.check(broker.record(.approveTap(targetFingerprint: "axbutton|send"), for: confirmation.id), "tap is recorded")
            recorder.equal(broker.consume(id: confirmation.id, task: task, binding: binding()), .approved, "first consume approves")
            recorder.equal(
                broker.consume(id: confirmation.id, task: task, binding: binding()),
                .rejected(reason: "already_used"),
                "second consume is rejected"
            )
        },

        TestDefinition(name: "AuthorizationTests.expiresAfter30Seconds") { recorder in
            let clock = Clock(start)
            let broker = AuthorizationBroker(clock: { clock.now })
            let task = TaskState(taskID: TaskID("task-1"))
            let confirmation = broker.request(binding(), question: "Send?")
            _ = broker.record(.approveTap(targetFingerprint: "axbutton|send"), for: confirmation.id)
            clock.advance(31)
            recorder.equal(broker.consume(id: confirmation.id, task: task, binding: binding()), .rejected(reason: "expired"), "holds expire")
            recorder.equal(broker.pendingCount(), 0, "expired confirmation is not pending")
        },

        TestDefinition(name: "AuthorizationTests.revisionAndBindingChangesReject") { recorder in
            let clock = Clock(start)
            let broker = AuthorizationBroker(clock: { clock.now })
            var task = TaskState(taskID: TaskID("task-1"))
            let confirmation = broker.request(binding(), question: "Send?")
            _ = broker.record(.approveTap(targetFingerprint: "axbutton|send"), for: confirmation.id)

            task = task.corrected()
            recorder.equal(
                broker.consume(id: confirmation.id, task: task, binding: binding(revision: task.revision)),
                .rejected(reason: "revision_changed"),
                "a correction invalidates the hold"
            )
            recorder.equal(
                broker.consume(id: confirmation.id, task: TaskState(taskID: TaskID("task-1")), binding: binding(digest: "other")),
                .rejected(reason: "binding_changed"),
                "different content is rejected"
            )
        },

        TestDefinition(name: "AuthorizationTests.purchaseNeedsSpeechAndTap") { recorder in
            let clock = Clock(start)
            let broker = AuthorizationBroker(clock: { clock.now })
            let task = TaskState(taskID: TaskID("task-1"))
            let purchase = binding(.purchase, targets: ["https://store.example/checkout"])
            let confirmation = broker.request(purchase, question: "Buy this?")

            _ = broker.record(.approveTap(targetFingerprint: "axbutton|buy"), for: confirmation.id)
            recorder.equal(
                broker.consume(id: confirmation.id, task: task, binding: purchase),
                .rejected(reason: "requires_spoken_yes_and_approve_tap"),
                "tap alone cannot buy"
            )
            _ = broker.record(.spokenYes(afterQuestion: true), for: confirmation.id)
            recorder.equal(broker.consume(id: confirmation.id, task: task, binding: purchase), .approved, "speech plus tap approves")
        },

        TestDefinition(name: "AuthorizationTests.modelCannotAssertSpokenYes") { recorder in
            let clock = Clock(start)
            let broker = AuthorizationBroker(clock: { clock.now })
            let confirmation = broker.request(binding(), question: "Send?")
            recorder.check(!broker.record(.spokenYes(afterQuestion: false), for: confirmation.id), "a yes without a preceding question is refused")
            recorder.check(!broker.record(.approveTap(targetFingerprint: ""), for: confirmation.id), "an empty tap fingerprint is refused")
            recorder.equal(
                broker.consume(id: confirmation.id, task: TaskState(taskID: TaskID("task-1")), binding: binding()),
                .rejected(reason: "missing_confirmation"),
                "no evidence was recorded"
            )
        },

        TestDefinition(name: "AuthorizationTests.cancelledTaskRejects") { recorder in
            let clock = Clock(start)
            let broker = AuthorizationBroker(clock: { clock.now })
            let task = TaskState(taskID: TaskID("task-1")).cancelling()
            let confirmation = broker.request(binding(revision: task.revision), question: "Send?")
            _ = broker.record(.approveTap(targetFingerprint: "axbutton|send"), for: confirmation.id)
            recorder.equal(
                broker.consume(id: confirmation.id, task: task, binding: binding(revision: task.revision)),
                .rejected(reason: "cancelled"),
                "cancelled work cannot be approved"
            )
        },

        TestDefinition(name: "AuthorizationTests.invalidateClearsHold") { recorder in
            let clock = Clock(start)
            let broker = AuthorizationBroker(clock: { clock.now })
            let task = TaskState(taskID: TaskID("task-1"))
            let confirmation = broker.request(binding(), question: "Send?")
            recorder.equal(broker.pendingCount(), 1, "hold is pending")
            broker.invalidate(confirmation.id)
            recorder.equal(broker.pendingCount(), 0, "hold is cleared")
            recorder.equal(
                broker.consume(id: confirmation.id, task: task, binding: binding()),
                .rejected(reason: "unknown_confirmation"),
                "invalidated hold cannot be approved"
            )
        },

        TestDefinition(name: "AuthorizationTests.localWriteAllowsTapOnly") { recorder in
            let clock = Clock(start)
            let broker = AuthorizationBroker(clock: { clock.now })
            let task = TaskState(taskID: TaskID("task-1"))
            let write = binding(.localWrite, targets: ["/tmp/out.txt"])
            let confirmation = broker.request(write, question: "Save?")
            _ = broker.record(.approveTap(targetFingerprint: "axbutton|save"), for: confirmation.id)
            recorder.equal(broker.consume(id: confirmation.id, task: task, binding: write), .approved, "local writes need one approval")
        },
    ]
}
