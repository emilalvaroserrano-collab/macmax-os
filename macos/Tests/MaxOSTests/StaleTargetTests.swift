import AgentCore
import Foundation

enum StaleTargetTests {
    struct TextEditScenario {
        let fake: FakeDesktop
        let windowA: WindowRef
        let windowB: WindowRef
        let observationA: Observation
        let targetA: ObservedElement
        let lease: InputLease
        let task: TaskState
    }

    /// Two TextEdit windows in one process, same title, same field labels, same fingerprint.
    /// Nothing except window identity and focus tells them apart.
    static func makeTextEditScenario() async throws -> TextEditScenario {
        let fake = FakeDesktop()
        let windowA = WindowRef("win|4242|doc-a")
        let windowB = WindowRef("win|4242|doc-b")
        let field = FakeDesktop.ElementTemplate(
            role: "AXTextField",
            identifier: "name",
            label: "Name",
            value: "",
            focused: true,
            bounds: DesktopRect(x: 140, y: 160, width: 240, height: 24),
            actions: ["AXConfirm"],
            ancestry: [AncestryEntry(role: "AXWindow", label: "Untitled")]
        )
        fake.addWindow(
            ref: windowA,
            bundleID: "com.apple.TextEdit",
            pid: 4242,
            title: "Untitled",
            bounds: DesktopRect(x: 100, y: 100, width: 700, height: 500),
            elements: [field]
        )
        fake.addWindow(
            ref: windowB,
            bundleID: "com.apple.TextEdit",
            pid: 4242,
            title: "Untitled",
            bounds: DesktopRect(x: 100, y: 100, width: 700, height: 500),
            elements: [field]
        )
        let observationA = try await fake.observe(.focusedWindow)
        let resolved = try ElementIndex(observationA).resolve(TargetQuery(label: "Name")).element
        let task = TaskState(taskID: TaskID("task-textedit"))
        let lease = try InputLease.mint(
            leaseID: "lease-a",
            task: task,
            observation: observationA,
            target: resolved,
            now: Date(timeIntervalSince1970: 1_800_000_000)
        )
        return TextEditScenario(
            fake: fake,
            windowA: windowA,
            windowB: windowB,
            observationA: observationA,
            targetA: resolved,
            lease: lease,
            task: task
        )
    }

    static let tests: [TestDefinition] = [
        TestDefinition(name: "StaleTargetTests.textEditFocusSwitchRejectsDelayedReply") { recorder in
            let scenario = try await makeTextEditScenario()
            let fake = scenario.fake
            recorder.equal(scenario.observationA.window?.ref, scenario.windowA, "initial observation is window A")
            recorder.check(
                scenario.lease.targetFingerprint?.contains("axtextfield|name|name") == true,
                "lease binds the identical field fingerprint"
            )

            // The user switches to the other TextEdit window while a reply is in flight.
            fake.userFocus(scenario.windowB)
            let fresh = try await fake.observe(.focusedWindow)
            recorder.equal(fresh.window?.ref, scenario.windowB, "fresh observation sees window B")
            recorder.check(fresh.id != scenario.observationA.id, "fresh observation has a new id")
            recorder.check(fresh.generation > scenario.observationA.generation, "generation advanced")

            let executor = DesktopExecutor(controller: fake)
            let executed = await executor.execute(
                .typeText(target: scenario.targetA.ref, text: "reply meant for A", clearFirst: false, submit: false),
                lease: scenario.lease,
                task: scenario.task,
                current: fresh
            )

            recorder.check(!executed.dispatched, "stale command is not dispatched")
            recorder.equal(executed.result.status, .failed, "stale command fails")
            recorder.equal(executed.result.reason, "stale_target", "failure reason is stale_target")
            recorder.check(executed.freshObservation != nil, "executor returns a fresh observation")
            recorder.equal(executed.freshObservation?.window?.ref, scenario.windowB, "fresh observation is window B")
            recorder.check(fake.keystrokesByWindow[scenario.windowB] == nil, "zero keystrokes reach window B")
            recorder.check(fake.keystrokesByWindow[scenario.windowA] == nil, "zero keystrokes reach window A")
            recorder.check(fake.performedActions.isEmpty, "no action reached the controller input path")
        },

        TestDefinition(name: "StaleTargetTests.controllerLiveCheckRejectsFocusSwitch") { recorder in
            let scenario = try await makeTextEditScenario()
            let fake = scenario.fake
            fake.userFocus(scenario.windowB)

            // No fresh observation is supplied: the controller's own pre-dispatch recheck must reject.
            let result = await fake.perform(
                .typeText(target: scenario.targetA.ref, text: "late reply", clearFirst: false, submit: false),
                under: scenario.lease
            )

            recorder.equal(result.status, .failed, "direct perform fails")
            recorder.equal(result.reason, "stale_target", "direct perform reports stale_target")
            recorder.equal(result.data?["lease_reason"]?.stringValue, "focus_changed", "reason is focus_changed")
            recorder.check(fake.keystrokesByWindow[scenario.windowB] == nil, "zero keystrokes reach window B")
            recorder.check(fake.keystrokesByWindow[scenario.windowA] == nil, "zero keystrokes reach window A")
            recorder.check(fake.performedActions.isEmpty, "nothing was performed")
        },

        TestDefinition(name: "StaleTargetTests.freshLeaseOnWindowBIsAccepted") { recorder in
            let scenario = try await makeTextEditScenario()
            let fake = scenario.fake
            fake.userFocus(scenario.windowB)
            let fresh = try await fake.observe(.focusedWindow)
            let targetB = try ElementIndex(fresh).resolve(TargetQuery(label: "Name")).element
            let leaseB = try InputLease.mint(leaseID: "lease-b", task: scenario.task, observation: fresh, target: targetB)

            let executed = await DesktopExecutor(controller: fake).execute(
                .typeText(target: targetB.ref, text: "hello B", clearFirst: false, submit: false),
                lease: leaseB,
                task: scenario.task,
                current: fresh
            )

            recorder.check(executed.dispatched, "fresh lease dispatches")
            recorder.equal(executed.result.status, .done, "fresh lease succeeds")
            recorder.equal(fake.keystrokesByWindow[scenario.windowB], ["hello B"], "input goes only to window B")
            recorder.check(fake.keystrokesByWindow[scenario.windowA] == nil, "no input goes to window A")
        },

        TestDefinition(name: "StaleTargetTests.browserTabSwitchRejectsDelayedReply") { recorder in
            let fake = FakeDesktop()
            let browserRef = WindowRef("win|500|browser")
            let context = BrowserContextID("ctx-1")
            let tab1 = TabRef("tab-1")
            let tab2 = TabRef("tab-2")
            let field = FakeDesktop.ElementTemplate(
                role: "AXTextField",
                identifier: "q",
                label: "Search",
                value: "",
                focused: true,
                bounds: DesktopRect(x: 200, y: 80, width: 400, height: 28),
                ancestry: [AncestryEntry(role: "AXWebArea", label: "Search")]
            )
            fake.addBrowserWindow(
                ref: browserRef,
                bundleID: "com.google.Chrome",
                pid: 500,
                context: context,
                tabs: [
                    FakeDesktop.BrowserTabState(ref: tab1, origin: "https://example.com", title: "Example", elements: [field], text: ""),
                    FakeDesktop.BrowserTabState(ref: tab2, origin: "https://other.example", title: "Other", elements: [field], text: ""),
                ],
                activeTab: tab1
            )
            let observation1 = try await fake.observe(.browserTab(context: context, tab: tab1))
            recorder.equal(observation1.window?.browser?.tab, tab1, "observation starts on tab 1")
            let target1 = try ElementIndex(observation1).resolve(TargetQuery(label: "Search")).element
            let task = TaskState(taskID: TaskID("task-browser"))
            let lease = try InputLease.mint(leaseID: "lease-tab1", task: task, observation: observation1, target: target1)

            // Same browser window, user switches to a second tab with identical labels.
            fake.userSelectTab(context: context, tab: tab2)
            let fresh = try await fake.observe(.browserTab(context: context, tab: tab2))
            recorder.equal(fresh.window?.browser?.tab, tab2, "fresh observation sees tab 2")
            recorder.equal(fresh.window?.browser?.origin, "https://other.example", "fresh origin is tab 2")

            let executed = await DesktopExecutor(controller: fake).execute(
                .typeText(target: target1.ref, text: "reply meant for tab 1", clearFirst: false, submit: false),
                lease: lease,
                task: task,
                current: fresh
            )

            recorder.check(!executed.dispatched, "stale tab command is not dispatched")
            recorder.equal(executed.result.status, .failed, "stale tab command fails")
            recorder.equal(executed.result.reason, "stale_target", "reason is stale_target")
            recorder.equal(executed.freshObservation?.window?.browser?.tab, tab2, "fresh observation reports tab 2")
            recorder.check(fake.keystrokesByTab[tab2] == nil, "zero keystrokes reach tab 2")
            recorder.check(fake.keystrokesByTab[tab1] == nil, "zero keystrokes reach tab 1")
            recorder.check(fake.keystrokesByWindow[browserRef] == nil, "zero keystrokes reach the browser window")
            recorder.check(fake.performedActions.isEmpty, "no action reached the input path")

            // Direct controller recheck must also reject the old lease.
            let direct = await fake.perform(
                .typeText(target: target1.ref, text: "late tab reply", clearFirst: false, submit: false),
                under: lease
            )
            recorder.equal(direct.status, .failed, "direct tab perform fails")
            recorder.equal(direct.reason, "stale_target", "direct tab perform reports stale_target")
            recorder.check(fake.keystrokesByTab[tab2] == nil, "direct path still sends nothing to tab 2")
            recorder.check(fake.performedActions.isEmpty, "direct path performs nothing")
        },

        TestDefinition(name: "StaleTargetTests.stoppedTaskNeverDispatches") { recorder in
            let scenario = try await makeTextEditScenario()
            let fake = scenario.fake
            await fake.stop(scenario.task.taskID)
            let result = await fake.perform(
                .typeText(target: scenario.targetA.ref, text: "after stop", clearFirst: false, submit: false),
                under: scenario.lease
            )
            recorder.equal(result.status, .cancelled, "stopped task is cancelled")
            recorder.check(fake.keystrokesByWindow.isEmpty, "zero keystrokes after stop")
            recorder.check(fake.performedActions.isEmpty, "no action after stop")
        },
    ]
}
