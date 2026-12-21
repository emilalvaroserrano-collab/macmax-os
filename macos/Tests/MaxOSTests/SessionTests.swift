import AgentCore
import Foundation

enum SessionTests {
    static let tests: [TestDefinition] = [
        TestDefinition(name: "SessionTests.stopCancelsEverything") { recorder in
            let session = SessionControl()
            session.startListening()
            let task = session.beginTask(TaskID("t1"))
            recorder.equal(task.revision, Revision(1), "task starts at revision 1")
            session.noteDispatched(ActionID("a1"), taskID: task.taskID)
            let report = session.stop()
            recorder.equal(report.cancelledTasks, [TaskID("t1")], "reports cancelled tasks")
            recorder.equal(report.dispatchedActions, [ActionID("a1")], "reports already dispatched actions")
            recorder.check(report.releasedInputLease, "releases the input lease")
            recorder.check(!report.alreadyEnded, "first stop is not already ended")
            recorder.equal(session.currentPhase, .idle, "phase returns to idle")
            recorder.check(!session.isCurrent(taskID: task.taskID, revision: task.revision), "task is no longer current")
            recorder.check(report.summary.contains("may have taken effect"), "summary names uncertainty for dispatched work")
        },

        TestDefinition(name: "SessionTests.stopIsIdempotent") { recorder in
            let session = SessionControl()
            _ = session.beginTask(TaskID("t1"))
            _ = session.stop()
            let second = session.stop()
            recorder.check(second.alreadyEnded, "second stop reports already ended")
            recorder.equal(second.cancelledTasks, [], "nothing left to cancel")
        },

        TestDefinition(name: "SessionTests.correctionIncrementsRevision") { recorder in
            let session = SessionControl()
            let task = session.beginTask(TaskID("t1"))
            session.registerPendingCallback("cb-1")
            let corrected = session.correctTask(TaskID("t1"))
            recorder.equal(corrected?.revision, task.revision.next(), "revision advances")
            recorder.check(!session.isCurrent(taskID: TaskID("t1"), revision: task.revision), "old revision is stale")
            recorder.check(session.isCurrent(taskID: TaskID("t1"), revision: corrected!.revision), "new revision is current")
            recorder.check(!session.acceptCallback("cb-1"), "pending callbacks are dropped on correction")
        },

        TestDefinition(name: "SessionTests.pauseReleasesCallbacks") { recorder in
            let session = SessionControl()
            _ = session.beginTask(TaskID("t1"))
            session.registerPendingCallback("cb-1")
            session.pause()
            recorder.equal(session.currentPhase, .paused, "phase is paused")
            recorder.check(!session.acceptCallback("cb-1"), "callbacks do not run while paused")
            recorder.check(!session.isCurrent(taskID: TaskID("t1"), revision: Revision(1)), "tasks are not current while paused")
        },

        TestDefinition(name: "SessionTests.takeOverCancelsTasks") { recorder in
            let session = SessionControl()
            _ = session.beginTask(TaskID("t1"))
            _ = session.beginTask(TaskID("t2"))
            let cancelled = session.takeOver()
            recorder.equal(Set(cancelled), Set([TaskID("t1"), TaskID("t2")]), "both tasks are cancelled")
            recorder.equal(session.currentPhase, .takenOver, "phase is takenOver")
            let task = session.task(TaskID("t1"))
            recorder.check(task?.userTookOver == true, "task records takeover")
            recorder.check(task?.cancelled == true, "task is cancelled")
            session.resumeAfterTakeover()
            recorder.equal(session.currentPhase, .listening, "explicit return resumes listening")
        },

        TestDefinition(name: "SessionTests.acceptCallbackOnlyWhenRegistered") { recorder in
            let session = SessionControl()
            session.startListening()
            recorder.check(!session.acceptCallback("cb-1"), "unknown callback is refused")
            session.registerPendingCallback("cb-1")
            recorder.check(session.acceptCallback("cb-1"), "registered callback is accepted")
            recorder.check(!session.acceptCallback("cb-1"), "callback is one-use")
        },

        TestDefinition(name: "SessionTests.stopInvalidatesLease") { recorder in
            let session = SessionControl()
            let task = session.beginTask(TaskID("t1"))
            let observation = LeaseTests.baseObservation(elements: [LeaseTests.field])
            let lease = try InputLease.mint(task: task, observation: observation, target: LeaseTests.field)
            _ = session.stop()
            let result = LeaseValidator.validate(
                lease,
                task: TaskState(taskID: task.taskID).cancelling(),
                current: observation,
                now: Date(timeIntervalSince1970: 1_800_000_010)
            )
            recorder.equal(result.reason, .cancelled, "stop makes the lease invalid")
        },

        TestDefinition(name: "SessionTests.liveEventContract") { recorder in
            let call = ToolCall(id: "c1", name: "inspect", args: .object([:]))
            recorder.equal(LiveEvent.toolCalls([call]), .toolCalls([call]), "tool calls carry ToolCall values")
            recorder.equal(LiveEvent.reconnected(resumed: false), .reconnected(resumed: false), "reconnect reports resumption")
            recorder.equal(LiveEvent.interrupted, .interrupted, "barge-in event is stable")
            let usage = Usage(audioInTokens: 10, textOutTokens: 2) + Usage(audioInTokens: 5, videoInTokens: 1)
            recorder.equal(usage.audioInTokens, 15, "usage adds audio in")
            recorder.equal(usage.textOutTokens, 2, "usage keeps text out")
            recorder.equal(usage.totalTokens, 18, "usage totals every bucket")
        },
    ]
}
