import AgentCore
import Foundation

enum ManifestTests {
    static func registry(
        manifest: ToolManifest? = nil,
        handlers: [String: ToolHandler]? = nil
    ) throws -> ToolRegistry {
        let resolvedManifest = try manifest ?? ToolManifest.bundled()
        let enabledNames = resolvedManifest.tools.filter(\.enabled).compactMap(\.macName)
        var resolvedHandlers: [String: ToolHandler] = [:]
        for name in enabledNames {
            resolvedHandlers[name] = ClosureToolHandler { call in
                .done("handled \(call.name)")
            }
        }
        for (key, value) in handlers ?? [:] {
            resolvedHandlers[key] = value
        }
        return try ToolRegistry(manifest: resolvedManifest, handlers: resolvedHandlers)
    }

    static func sourceNames() throws -> [String] {
        let text = try String(contentsOf: TestPaths.androidDeclarations, encoding: .utf8)
        let regex = try NSRegularExpression(pattern: #"\{"name":"([a-z0-9_]+)""#)
        let range = NSRange(text.startIndex..., in: text)
        return regex.matches(in: text, range: range).compactMap { match in
            guard let matchRange = Range(match.range(at: 1), in: text) else { return nil }
            return String(text[matchRange])
        }
    }

    static let tests: [TestDefinition] = [
        TestDefinition(name: "ManifestTests.bundledManifestValidates") { recorder in
            let manifest = try ToolManifest.bundled()
            try ToolManifestValidator.validate(manifest)
            recorder.equal(manifest.version, 1, "manifest version")
            recorder.check(manifest.tools.count >= 101, "includes Android dispositions and native tools")
        },

        TestDefinition(name: "ManifestTests.sourceDeclarationsMatchToolDeclarations") { recorder in
            let manifest = try ToolManifest.bundled()
            let names = try sourceNames()
            recorder.equal(names.count, 86, "ToolDeclarations.kt has 86 declarations")
            recorder.equal(manifest.sourceDeclarationCount, 86, "manifest records 86 declarations")
            try ToolManifestValidator.validate(manifest, sourceNames: names)
            let manifestNames = manifest.sourceDeclarations.map(\.sourceName)
            recorder.equal(Set(manifestNames), Set(names), "every source declaration has a disposition")
        },

        TestDefinition(name: "ManifestTests.draftSmsIsTrackedThoughProseOmitsIt") { recorder in
            let manifest = try ToolManifest.bundled()
            let entry = manifest.entry(sourceName: "draft_sms")
            recorder.check(entry != nil, "draft_sms is in the manifest")
            recorder.equal(entry?.disposition, .exclude, "draft_sms is excluded on macOS for now")
            recorder.equal(entry?.enabled, false, "draft_sms is disabled")
            let sendSms = manifest.entry(sourceName: "send_sms")
            recorder.equal(sendSms?.disposition, .exclude, "send_sms is excluded")
        },

        TestDefinition(name: "ManifestTests.deferredModulesCannotExecute") { recorder in
            let manifest = try ToolManifest.bundled()
            let deferredPrefixes = ["play_game", "stop_game", "vault_", "email_", "studio_", "doc_", "code_"]
            let deferred = manifest.tools.filter { tool in
                deferredPrefixes.contains { prefix in
                    prefix.hasSuffix("_") ? tool.sourceName.hasPrefix(prefix) : tool.sourceName == prefix
                }
            }
            recorder.check(!deferred.isEmpty, "there are deferred module declarations")
            for tool in deferred {
                recorder.equal(tool.disposition, .defer, "\(tool.sourceName) is deferred")
                recorder.equal(tool.enabled, false, "\(tool.sourceName) is disabled")
                recorder.check(tool.handler == nil, "\(tool.sourceName) has no handler")
            }
        },

        TestDefinition(name: "ManifestTests.nonExecutableDispositionsAreDisabled") { recorder in
            let manifest = try ToolManifest.bundled()
            for tool in manifest.tools where tool.isNonExecutableDisposition {
                recorder.equal(tool.enabled, false, "\(tool.sourceName) (\(tool.disposition.rawValue)) must be disabled")
            }
        },

        TestDefinition(name: "ManifestTests.enabledToolsAllHaveSchemasAndHandlers") { recorder in
            let manifest = try ToolManifest.bundled()
            let registry = try registry(manifest: manifest)
            let enabled = manifest.tools.filter(\.enabled)
            recorder.equal(enabled.count, 5, "first PR enables five read-only/session tools")
            recorder.equal(Set(registry.enabledToolNames()), Set(enabled.compactMap(\.macName)), "registry exposes exactly the enabled tools")
            recorder.equal(registry.declarations().count, enabled.count, "one schema per enabled tool")
            for declaration in registry.declarations() {
                recorder.check(MacToolSchemas.catalog[declaration.name] != nil, "\(declaration.name) schema is cataloged")
            }
        },

        TestDefinition(name: "ManifestTests.registryRejectsEnabledToolWithoutHandler") { recorder in
            let manifest = try ToolManifest.bundled()
            do {
                _ = try ToolRegistry(manifest: manifest, handlers: [:])
                recorder.fail("registry must reject missing handlers")
            } catch let error as ToolManifestError {
                recorder.check(
                    error.description.contains("Enabled tool without handler"),
                    "error names the missing handler, got \(error)"
                )
            }
        },

        TestDefinition(name: "ManifestTests.disabledToolCannotDispatch") { recorder in
            let registry = try registry()
            let result = await registry.dispatch(ToolCall(id: "c1", name: "click", args: .object(["target_ref": "x#0"])))
            recorder.equal(result.status, .blocked, "disabled click is blocked")
            recorder.equal(result.reason, "tool_not_enabled", "reason is tool_not_enabled")

            let deferred = await registry.dispatch(ToolCall(id: "c2", name: "vault_fill", args: .object([:])))
            recorder.equal(deferred.status, .blocked, "deferred tool is blocked")
            recorder.equal(deferred.reason, "unknown_tool", "deferred tools are not registered at all")
        },

        TestDefinition(name: "ManifestTests.unknownToolBlocked") { recorder in
            let registry = try registry()
            let result = await registry.dispatch(ToolCall(id: "c1", name: "launch_missiles", args: .object([:])))
            recorder.equal(result.status, .blocked, "unknown tool is blocked")
            recorder.equal(result.reason, "unknown_tool", "reason is unknown_tool")
        },

        TestDefinition(name: "ManifestTests.enabledToolDispatches") { recorder in
            let registry = try registry()
            let result = await registry.dispatch(ToolCall(id: "c1", name: "inspect", args: .object([:])))
            recorder.equal(result.status, .done, "enabled inspect dispatches")
            recorder.equal(result.summary, "handled inspect", "handler ran")
        },

        TestDefinition(name: "ManifestTests.nativeToolsListed") { recorder in
            let manifest = try ToolManifest.bundled()
            let required = [
                "list_windows", "focus_window", "arrange_window", "inspect_selection", "select_menu",
                "shortcut", "hover", "click", "drag_between", "find_files", "open_file", "save_as",
                "reveal_file", "select_tab", "inspect_download",
            ]
            for name in required {
                recorder.check(manifest.entry(macName: name) != nil, "native tool \(name) is in the manifest")
            }
            recorder.equal(manifest.nativeTools.count, 15, "15 native Mac tools")
            for tool in manifest.nativeTools {
                recorder.equal(tool.disposition, .new, "\(tool.sourceName) is native")
            }
        },

        TestDefinition(name: "ManifestTests.schemasAreAndroidFree") { recorder in
            let forbidden = ["home_next", "home_previous", "app_drawer", "quick_settings", "AccessibilityService", "com.maxos.app"]
            for (name, schema) in MacToolSchemas.catalog {
                let encoded = try JSONEncoder().encode(schema)
                let text = String(decoding: encoded, as: UTF8.self)
                for token in forbidden {
                    recorder.check(!text.localizedCaseInsensitiveContains(token), "schema \(name) must not mention \(token)")
                }
                recorder.equal(schema.name, name, "schema key matches its name")
                recorder.check(!schema.description.isEmpty, "schema \(name) has a description")
            }
        },
    ]
}
