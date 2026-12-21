import AgentCore
import Foundation

enum ContractFixtureTests {
    static func date(_ string: String) -> Date {
        ISO8601DateFormatter().date(from: string) ?? Date(timeIntervalSince1970: 0)
    }

    static let tests: [TestDefinition] = [
        TestDefinition(name: "ContractFixtureTests.toolCallDecodes") { recorder in
            let call = try JSONDecoder().decode(ToolCall.self, from: TestPaths.fixture("tool-call-inspect.json"))
            recorder.equal(call.id, "call-1", "call id")
            recorder.equal(call.name, "inspect", "call name")
            recorder.equal(call.args["window_ref"]?.stringValue, "win|4242|doc-a", "args are preserved")
            let encoded = try JSONEncoder().encode(call)
            let text = String(decoding: encoded, as: UTF8.self)
            recorder.check(text.contains("\"args\""), "encodes args key")
        },

        TestDefinition(name: "ContractFixtureTests.toolResultDecodesDone") { recorder in
            let result = try JSONDecoder().decode(ToolResult.self, from: TestPaths.fixture("tool-result-done.json"))
            recorder.equal(result.status, .done, "done status")
            recorder.check(result.isVerifiedSuccess, "explicit done is verified success")
            recorder.check(result.screenAfter != nil, "screen_after decodes")
            recorder.check(result.now != nil, "now decodes")
            let encoded = try JSONEncoder().encode(result)
            let text = String(decoding: encoded, as: UTF8.self)
            recorder.check(text.contains("\"screen_after\""), "encodes the wire key screen_after")
            recorder.check(!text.contains("screenAfter"), "never encodes a Swift property name")
        },

        TestDefinition(name: "ContractFixtureTests.uncertainResultIsNotSuccess") { recorder in
            let result = try JSONDecoder().decode(ToolResult.self, from: TestPaths.fixture("tool-result-uncertain.json"))
            recorder.equal(result.status, .failed, "uncertain outcome is failed, not done")
            recorder.check(!result.isVerifiedSuccess, "uncertain is never verified success")
            recorder.equal(result.data?["uncertain"]?.boolValue, true, "flags uncertainty")
            recorder.equal(result.data?["reconcile"]?.boolValue, true, "asks for reconciliation")
        },

        TestDefinition(name: "ContractFixtureTests.staleResultDecodes") { recorder in
            let result = try JSONDecoder().decode(ToolResult.self, from: TestPaths.fixture("tool-result-stale.json"))
            recorder.equal(result.status, .failed, "stale result is failed")
            recorder.equal(result.reason, "stale_target", "reason is stale_target")
            recorder.equal(result.data?["lease_reason"]?.stringValue, "focus_changed", "names the lease invalidation")
            recorder.check(result.data?["fresh_observation"]?.stringValue?.isEmpty == false, "carries a fresh observation")
        },

        TestDefinition(name: "ContractFixtureTests.observationDecodes") { recorder in
            let observation = try JSONDecoder().decode(Observation.self, from: TestPaths.fixture("observation-window-a.json"))
            recorder.equal(observation.id, ObservationID("obs-a"), "observation id")
            recorder.equal(observation.window?.ref, WindowRef("win|4242|doc-a"), "window ref")
            recorder.equal(observation.scope, .window(WindowRef("win|4242|doc-a")), "scope round-trips through its wire form")
            recorder.equal(observation.elements.count, 1, "one element")
            recorder.equal(observation.elements.first?.label, "Name", "element label")
            let encoded = try JSONEncoder().encode(observation)
            let text = String(decoding: encoded, as: UTF8.self)
            recorder.check(text.contains("\"scope\":\"window\""), "scope encodes as a tagged object")
        },

        TestDefinition(name: "ContractFixtureTests.leaseDecodesAndValidates") { recorder in
            let lease = try JSONDecoder().decode(InputLease.self, from: TestPaths.fixture("input-lease-window-a.json"))
            recorder.equal(lease.leaseID, "lease-1", "lease id")
            recorder.equal(lease.windowRef, WindowRef("win|4242|doc-a"), "window ref")
            recorder.equal(lease.targetFingerprint, "axtextfield|name|name|axwindow:draft a:", "fingerprint")

            let observation = try JSONDecoder().decode(Observation.self, from: TestPaths.fixture("observation-window-a.json"))
            let task = TaskState(taskID: TaskID("task-1"))
            let fresh = LeaseValidator.validate(lease, task: task, current: observation, now: date("2026-12-21T10:00:10Z"))
            recorder.equal(fresh, .valid, "fixture lease is valid within 30s")
            let expired = LeaseValidator.validate(lease, task: task, current: observation, now: date("2026-12-21T10:00:31Z"))
            recorder.equal(expired.reason, .expired, "fixture lease expires after 30s")
        },

        TestDefinition(name: "ContractFixtureTests.schemasAreValidJSON") { recorder in
            let names = [
                "tool-call.schema.json",
                "tool-result.schema.json",
                "observation.schema.json",
                "input-lease.schema.json",
                "tool-manifest.schema.json",
            ]
            for name in names {
                let data = try TestPaths.schema(name)
                let object = try JSONSerialization.jsonObject(with: data)
                guard let map = object as? [String: Any] else {
                    recorder.fail("\(name) is not a JSON object")
                    continue
                }
                recorder.check(map["$schema"] != nil, "\(name) declares $schema")
                recorder.check(map["type"] != nil || map["$ref"] != nil, "\(name) has a type")
            }
        },

        TestDefinition(name: "ContractFixtureTests.manifestFixtureMatchesGenerated") { recorder in
            let generated = try ToolManifest.bundled()
            let onDisk = try JSONDecoder().decode(
                ToolManifest.self,
                from: Data(contentsOf: TestPaths.contracts.appendingPathComponent("tool-manifest.json"))
            )
            recorder.equal(onDisk, generated, "embedded manifest matches macos/contracts/tool-manifest.json")
        },
    ]
}
