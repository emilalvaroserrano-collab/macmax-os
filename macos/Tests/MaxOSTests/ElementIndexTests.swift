import AgentCore
import Foundation

enum ElementIndexTests {
    static func element(
        _ index: Int,
        role: String = "AXButton",
        label: String? = nil,
        identifier: String? = nil,
        enabled: Bool = true,
        secure: Bool = false,
        ancestry: [AncestryEntry] = []
    ) -> ObservedElement {
        ObservedElement(
            ref: TargetRef("obs-1#\(index)"),
            role: role,
            identifier: identifier,
            label: label,
            enabled: enabled,
            secure: secure,
            bounds: DesktopRect(x: Double(10 * index), y: 0, width: 80, height: 24),
            ancestry: ancestry
        )
    }

    static func observation(_ elements: [ObservedElement], id: ObservationID = ObservationID("obs-1")) -> Observation {
        let window = WindowIdentity(
            ref: WindowRef("win|1|main"),
            bundleID: "com.example.App",
            pid: 1,
            token: "token",
            title: "Main",
            bounds: DesktopRect(x: 0, y: 0, width: 800, height: 600),
            display: DisplayTransform(displayID: 1, originX: 0, originY: 0, width: 800, height: 600, scale: 2)
        )
        return Observation(
            id: id,
            generation: Generation(1),
            observedAt: "2026-12-21T10:00:00Z",
            scope: .window(window.ref),
            focusedWindow: window,
            window: window,
            elements: elements
        )
    }

    static let tests: [TestDefinition] = [
        TestDefinition(name: "ElementIndexTests.resolvesUniqueLabel") { recorder in
            let index = ElementIndex(observation([element(0, label: "Save"), element(1, label: "Cancel")]))
            let resolved = try index.resolve(TargetQuery(label: "Save"))
            recorder.equal(resolved.element.ref, TargetRef("obs-1#0"), "resolves the unique Save button")
        },

        TestDefinition(name: "ElementIndexTests.caseInsensitiveLabel") { recorder in
            let index = ElementIndex(observation([element(0, label: "Save")]))
            let resolved = try index.resolve(TargetQuery(label: "save"))
            recorder.equal(resolved.element.ref, TargetRef("obs-1#0"), "labels match case-insensitively")
        },

        TestDefinition(name: "ElementIndexTests.ambiguousSaveRejected") { recorder in
            let index = ElementIndex(observation([element(0, label: "Save"), element(1, label: "Save")]))
            do {
                _ = try index.resolve(TargetQuery(label: "Save"))
                recorder.fail("two identical Save buttons must not resolve")
            } catch let error as ElementResolutionError {
                recorder.equal(error, .ambiguous([TargetRef("obs-1#0"), TargetRef("obs-1#1")]), "ambiguity lists both candidates")
            }
        },

        TestDefinition(name: "ElementIndexTests.indexDisambiguates") { recorder in
            let index = ElementIndex(observation([element(0, label: "Save"), element(1, label: "Save")]))
            let resolved = try index.resolve(TargetQuery(label: "Save", index: 1))
            recorder.equal(resolved.element.ref, TargetRef("obs-1#1"), "index selects the second candidate")
            do {
                _ = try index.resolve(TargetQuery(label: "Save", index: 5))
                recorder.fail("out-of-range index must not resolve")
            } catch let error as ElementResolutionError {
                recorder.equal(error, .notFound(TargetQuery(label: "Save", index: 5)), "out-of-range index is not found")
            }
        },

        TestDefinition(name: "ElementIndexTests.notFound") { recorder in
            let index = ElementIndex(observation([element(0, label: "Save")]))
            do {
                _ = try index.resolve(TargetQuery(label: "Print"))
                recorder.fail("missing element must not resolve")
            } catch let error as ElementResolutionError {
                recorder.equal(error, .notFound(TargetQuery(label: "Print")), "missing element reports notFound")
            }
        },

        TestDefinition(name: "ElementIndexTests.staleObservationRefRejected") { recorder in
            let index = ElementIndex(observation([element(0, label: "Save")]))
            do {
                _ = try index.resolve(TargetQuery(ref: TargetRef("obs-0#0")))
                recorder.fail("an old observation ref must not resolve")
            } catch let error as ElementResolutionError {
                recorder.equal(error, .staleObservation(expected: ObservationID("obs-1"), received: ObservationID("obs-0")), "stale ref names both observations")
            }
            do {
                _ = try index.resolve(TargetQuery(ref: TargetRef("foreign#0")))
                recorder.fail("a foreign ref must not resolve")
            } catch let error as ElementResolutionError {
                recorder.equal(error, .staleObservation(expected: ObservationID("obs-1"), received: ObservationID("foreign")), "foreign ref names the observation it belongs to")
            }
        },

        TestDefinition(name: "ElementIndexTests.secureElementNeedsAllow") { recorder in
            let index = ElementIndex(observation([element(0, role: "AXSecureTextField", label: "Password", secure: true)]))
            do {
                _ = try index.resolve(TargetQuery(label: "Password"))
                recorder.fail("secure elements must not resolve by default")
            } catch let error as ElementResolutionError {
                recorder.equal(error, .notFound(TargetQuery(label: "Password")), "secure element is withheld")
            }
            let allowed = try index.resolve(TargetQuery(label: "Password", allowSecure: true))
            recorder.equal(allowed.element.ref, TargetRef("obs-1#0"), "secure element resolves only when explicitly allowed")
        },

        TestDefinition(name: "ElementIndexTests.disabledElementNeedsOverride") { recorder in
            let index = ElementIndex(observation([element(0, label: "Send", enabled: false)]))
            do {
                _ = try index.resolve(TargetQuery(label: "Send"))
                recorder.fail("disabled elements must not resolve for actions")
            } catch let error as ElementResolutionError {
                recorder.equal(error, .notFound(TargetQuery(label: "Send")), "disabled element is not actionable")
            }
            let allowed = try index.resolve(TargetQuery(label: "Send", requireEnabled: false))
            recorder.equal(allowed.element.ref, TargetRef("obs-1#0"), "disabled element resolves for inspection")
        },

        TestDefinition(name: "ElementIndexTests.emptyQueryMatchesNothing") { recorder in
            let index = ElementIndex(observation([element(0, label: "Save"), element(1, label: "Cancel")]))
            do {
                _ = try index.resolve(TargetQuery())
                recorder.fail("an empty query must not match every element")
            } catch let error as ElementResolutionError {
                recorder.equal(error, .notFound(TargetQuery()), "empty query is not found")
            }
        },

        TestDefinition(name: "ElementIndexTests.ancestryFilters") { recorder in
            let elements = [
                element(0, label: "OK", ancestry: [AncestryEntry(role: "AXSheet", label: "Preferences")]),
                element(1, label: "OK", ancestry: [AncestryEntry(role: "AXSheet", label: "Export")]),
            ]
            let index = ElementIndex(observation(elements))
            let resolved = try index.resolve(TargetQuery(label: "OK", ancestry: ["Export"]))
            recorder.equal(resolved.element.ref, TargetRef("obs-1#1"), "ancestry selects the right OK button")
            do {
                _ = try index.resolve(TargetQuery(label: "OK", ancestry: ["Missing"]))
                recorder.fail("unknown ancestry must not match")
            } catch let error as ElementResolutionError {
                recorder.equal(error, .notFound(TargetQuery(label: "OK", ancestry: ["Missing"])), "unknown ancestry is not found")
            }
        },

        TestDefinition(name: "ElementIndexTests.fingerprintStableAcrossObservations") { recorder in
            let one = observation([element(0, label: "Save", identifier: "save-button")], id: ObservationID("obs-1"))
            let two = observation([element(0, label: "Save", identifier: "save-button")], id: ObservationID("obs-2"))
            let first = try ElementIndex(one).resolve(TargetQuery(label: "Save")).fingerprint
            let second = try ElementIndex(two).resolve(TargetQuery(label: "Save")).fingerprint
            recorder.equal(first, second, "fingerprint excludes the observation id")
            let other = try ElementIndex(observation([element(0, label: "Cancel", identifier: "save-button")])).resolve(TargetQuery(label: "Cancel")).fingerprint
            recorder.check(first != other, "different labels have different fingerprints")
        },
    ]
}
