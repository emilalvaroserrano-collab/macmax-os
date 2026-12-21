import AgentCore
import Foundation

enum LeaseTests {
    static let display = DisplayTransform(displayID: 1, originX: 0, originY: 0, width: 1512, height: 982, scale: 2)

    static func baseObservation(
        id: ObservationID = ObservationID("obs-1"),
        generation: Generation = Generation(1),
        window: WindowIdentity? = nil,
        focused: WindowIdentity? = nil,
        elements: [ObservedElement] = []
    ) -> Observation {
        let identity = window ?? WindowIdentity(
            ref: WindowRef("win|4242|doc-a"),
            bundleID: "com.apple.TextEdit",
            pid: 4242,
            token: "com.apple.TextEdit:4242:doc-a",
            title: "Draft A",
            bounds: DesktopRect(x: 100, y: 100, width: 700, height: 500),
            display: display,
            documentID: DocumentID("doc-a")
        )
        return Observation(
            id: id,
            generation: generation,
            observedAt: "2026-12-21T10:00:00Z",
            scope: .window(identity.ref),
            focusedWindow: focused ?? identity,
            window: identity,
            elements: elements
        )
    }

    static let field = ObservedElement(
        ref: TargetRef("obs-1#0"),
        role: "AXTextField",
        identifier: "name",
        label: "Name",
        bounds: DesktopRect(x: 140, y: 160, width: 240, height: 24),
        ancestry: [AncestryEntry(role: "AXWindow", label: "Draft A")]
    )

    static func mintedLease(
        task: TaskState = TaskState(taskID: TaskID("task-1")),
        observation: Observation? = nil,
        target: ObservedElement? = field
    ) throws -> InputLease {
        let obs = observation ?? baseObservation(elements: [field])
        return try InputLease.mint(
            leaseID: "lease-1",
            task: task,
            observation: obs,
            target: target,
            now: Date(timeIntervalSince1970: 1_800_000_000)
        )
    }

    static let now = Date(timeIntervalSince1970: 1_800_000_010)

    static let tests: [TestDefinition] = [
        TestDefinition(name: "LeaseTests.validLeasePasses") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            let current = baseObservation(elements: [field])
            recorder.equal(LeaseValidator.validate(lease, task: task, current: current, now: now), .valid, "unchanged lease is valid")
        },

        TestDefinition(name: "LeaseTests.revisionChangeRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            let corrected = task.corrected()
            let result = LeaseValidator.validate(lease, task: corrected, current: baseObservation(elements: [field]), now: now)
            recorder.equal(result.reason, .revisionChanged, "a correction invalidates the lease")
            recorder.check(!result.isValid, "result is not valid")
        },

        TestDefinition(name: "LeaseTests.cancelledTaskRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            let result = LeaseValidator.validate(lease, task: task.cancelling(), current: baseObservation(elements: [field]), now: now)
            recorder.equal(result.reason, .cancelled, "cancelled task invalidates the lease")
        },

        TestDefinition(name: "LeaseTests.userTakeoverRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            let result = LeaseValidator.validate(lease, task: task.takingOver(), current: baseObservation(elements: [field]), now: now)
            recorder.equal(result.reason, .userTookOver, "takeover invalidates the lease")
        },

        TestDefinition(name: "LeaseTests.pausedTaskRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            var paused = task
            paused.paused = true
            let result = LeaseValidator.validate(lease, task: paused, current: baseObservation(elements: [field]), now: now)
            recorder.equal(result.reason, .paused, "pause invalidates the lease")
        },

        TestDefinition(name: "LeaseTests.expiredLeaseRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            let late = Date(timeIntervalSince1970: 1_800_000_031)
            let result = LeaseValidator.validate(lease, task: task, current: baseObservation(elements: [field]), now: late)
            recorder.equal(result.reason, .expired, "leases expire after 30 seconds")
        },

        TestDefinition(name: "LeaseTests.invalidatedFlagRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            var lease = try mintedLease(task: task)
            lease.invalidated = true
            let result = LeaseValidator.validate(lease, task: task, current: baseObservation(elements: [field]), now: now)
            recorder.equal(result.reason, .invalidated, "an invalidated lease is rejected")
        },

        TestDefinition(name: "LeaseTests.generationChangeRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            let current = baseObservation(generation: Generation(2), elements: [field])
            let result = LeaseValidator.validate(lease, task: task, current: current, now: now)
            recorder.equal(result.reason, .staleGeneration, "a new observation generation invalidates the lease")
        },

        TestDefinition(name: "LeaseTests.focusChangeRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            let other = WindowIdentity(
                ref: WindowRef("win|4242|doc-b"),
                bundleID: "com.apple.TextEdit",
                pid: 4242,
                token: "com.apple.TextEdit:4242:doc-b",
                title: "Draft A",
                bounds: DesktopRect(x: 100, y: 100, width: 700, height: 500),
                display: display,
                documentID: DocumentID("doc-b")
            )
            let current = baseObservation(window: other, focused: other, elements: [field])
            let result = LeaseValidator.validate(lease, task: task, current: current, now: now)
            recorder.equal(result.reason, .focusChanged, "focus on another window invalidates the lease")
        },

        TestDefinition(name: "LeaseTests.geometryChangeRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            let moved = WindowIdentity(
                ref: WindowRef("win|4242|doc-a"),
                bundleID: "com.apple.TextEdit",
                pid: 4242,
                token: "com.apple.TextEdit:4242:doc-a",
                title: "Draft A",
                bounds: DesktopRect(x: 300, y: 100, width: 700, height: 500),
                display: display,
                documentID: DocumentID("doc-a")
            )
            let result = LeaseValidator.validate(lease, task: task, current: baseObservation(window: moved, focused: moved, elements: [field]), now: now)
            recorder.equal(result.reason, .geometryChanged, "moving the window invalidates the lease")
        },

        TestDefinition(name: "LeaseTests.documentChangeRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            let otherDoc = WindowIdentity(
                ref: WindowRef("win|4242|doc-a"),
                bundleID: "com.apple.TextEdit",
                pid: 4242,
                token: "com.apple.TextEdit:4242:doc-a",
                title: "Draft A",
                bounds: DesktopRect(x: 100, y: 100, width: 700, height: 500),
                display: display,
                documentID: DocumentID("doc-z")
            )
            let result = LeaseValidator.validate(lease, task: task, current: baseObservation(window: otherDoc, focused: otherDoc, elements: [field]), now: now)
            recorder.equal(result.reason, .documentChanged, "a different document invalidates the lease")
        },

        TestDefinition(name: "LeaseTests.browserChangeRejects") { recorder in
            let browserWindow = WindowIdentity(
                ref: WindowRef("win|500|browser"),
                bundleID: "com.google.Chrome",
                pid: 500,
                token: "chrome-token",
                title: "Example",
                bounds: DesktopRect(x: 100, y: 100, width: 1100, height: 700),
                display: display,
                browser: BrowserIdentity(context: BrowserContextID("ctx-1"), tab: TabRef("tab-1"), origin: "https://example.com")
            )
            let task = TaskState(taskID: TaskID("task-1"))
            let obs = baseObservation(id: ObservationID("obs-1"), window: browserWindow, focused: browserWindow)
            let lease = try mintedLease(task: task, observation: obs, target: nil)

            let switched = WindowIdentity(
                ref: browserWindow.ref,
                bundleID: browserWindow.bundleID,
                pid: browserWindow.pid,
                token: browserWindow.token,
                title: "Other",
                bounds: browserWindow.bounds,
                display: display,
                browser: BrowserIdentity(context: BrowserContextID("ctx-1"), tab: TabRef("tab-2"), origin: "https://other.example")
            )
            let result = LeaseValidator.validate(lease, task: task, current: baseObservation(window: switched, focused: switched), now: now)
            recorder.equal(result.reason, .browserChanged, "switching tabs invalidates the lease")
        },

        TestDefinition(name: "LeaseTests.missingTargetRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            let result = LeaseValidator.validate(lease, task: task, current: baseObservation(elements: []), now: now)
            recorder.equal(result.reason, .targetChanged, "a missing target invalidates the lease")
        },

        TestDefinition(name: "LeaseTests.duplicatedTargetRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            let twin = ObservedElement(
                ref: TargetRef("obs-1#1"),
                role: field.role,
                identifier: field.identifier,
                label: field.label,
                bounds: field.bounds,
                ancestry: field.ancestry
            )
            let result = LeaseValidator.validate(lease, task: task, current: baseObservation(elements: [field, twin]), now: now)
            recorder.equal(result.reason, .targetChanged, "a no-longer-unique target invalidates the lease")
        },

        TestDefinition(name: "LeaseTests.secureScreenRejects") { recorder in
            let task = TaskState(taskID: TaskID("task-1"))
            let lease = try mintedLease(task: task)
            let obs = baseObservation(elements: [field])
            let secure = Observation(
                id: obs.id,
                generation: obs.generation,
                observedAt: obs.observedAt,
                scope: obs.scope,
                focusedWindow: obs.focusedWindow,
                window: obs.window,
                elements: obs.elements,
                secure: true
            )
            let result = LeaseValidator.validate(lease, task: task, current: secure, now: now)
            recorder.equal(result.reason, .targetChanged, "a protected screen invalidates the lease")
        },

        TestDefinition(name: "LeaseTests.leaseRoundTripsThroughJSON") { recorder in
            let lease = try mintedLease()
            let data = try JSONEncoder().encode(lease)
            let decoded = try JSONDecoder().decode(InputLease.self, from: data)
            recorder.equal(decoded, lease, "lease survives JSON round trip")
            recorder.check(String(data: data, encoding: .utf8)?.contains("\"windowRef\"") == true, "encodes camelCase contract keys")
        },

        TestDefinition(name: "LeaseTests.secureTargetCannotBeLeased") { recorder in
            let secureField = ObservedElement(
                ref: TargetRef("obs-1#0"),
                role: "AXSecureTextField",
                label: "Password",
                secure: true,
                bounds: DesktopRect(x: 140, y: 160, width: 240, height: 24)
            )
            let observation = baseObservation(elements: [secureField])
            do {
                _ = try InputLease.mint(task: TaskState(taskID: TaskID("task-1")), observation: observation, target: secureField)
                recorder.fail("a secure field must never receive a lease")
            } catch let error as DesktopControllerError {
                recorder.equal(error, .permissionDenied("secure field"), "secure fields are refused")
            }
            do {
                let empty = Observation(
                    id: ObservationID("obs-empty"),
                    generation: Generation(1),
                    observedAt: "2026-12-21T10:00:00Z",
                    scope: .entireDesktop,
                    elements: []
                )
                _ = try InputLease.mint(task: TaskState(taskID: TaskID("task-1")), observation: empty)
                recorder.fail("an observation without a window must not mint a lease")
            } catch let error as DesktopControllerError {
                recorder.check(error.description.contains("No window identity"), "missing window identity is refused")
            }
        },
    ]
}
