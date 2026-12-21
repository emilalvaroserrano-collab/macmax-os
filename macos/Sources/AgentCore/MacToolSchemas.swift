import Foundation

public struct ToolSchema: Codable, Equatable, Sendable {
    public let name: String
    public let description: String
    public let parameters: JSONValue

    public init(name: String, description: String, parameters: JSONValue) {
        self.name = name
        self.description = description
        self.parameters = parameters
    }
}

/// Provider-facing schemas for enabled and planned Mac tools. Phone-specific fields are retired here.
public enum MacToolSchemas {
    private static func object(
        properties: [(String, JSONValue)],
        required: [String] = []
    ) -> JSONValue {
        var map: [String: JSONValue] = [:]
        for (key, value) in properties { map[key] = value }
        var object: [String: JSONValue] = [
            "type": "OBJECT",
            "properties": .object(map),
        ]
        if !required.isEmpty {
            object["required"] = .array(required.map(JSONValue.string))
        }
        return .object(object)
    }

    private static let stringType: JSONValue = .object(["type": "STRING"])
    private static let integerType: JSONValue = .object(["type": "INTEGER"])
    private static let booleanType: JSONValue = .object(["type": "BOOLEAN"])

    public static let catalog: [String: ToolSchema] = {
        var schemas: [ToolSchema] = [
            ToolSchema(
                name: "inspect",
                description: "Read the scoped window, document or browser tab as a compact list of elements with target references. Call before acting.",
                parameters: object(properties: [
                    ("window_ref", stringType),
                    ("tab_ref", stringType),
                    ("interactive_only", booleanType),
                ])
            ),
            ToolSchema(
                name: "annotate",
                description: "Briefly outline an element and show a short hint. Never clicks or changes content. Use in Show me mode.",
                parameters: object(properties: [
                    ("target_ref", stringType),
                    ("hint", stringType),
                ], required: ["target_ref", "hint"])
            ),
            ToolSchema(
                name: "whats_happening",
                description: "Report the current window, active goal, running tasks, last actions and pending approvals.",
                parameters: object(properties: [])
            ),
            ToolSchema(
                name: "stop_task",
                description: "Stop the named task or every running task immediately.",
                parameters: object(properties: [("task_id", stringType)])
            ),
            ToolSchema(
                name: "end_session",
                description: "End the conversation after saying goodbye.",
                parameters: object(properties: [])
            ),
            // New Mac-native tools. Schemas are defined now; disabled until their milestone lands.
            ToolSchema(
                name: "list_windows",
                description: "List eligible windows, optionally scoped to one bundle ID. Reports minimized state and never switches Spaces.",
                parameters: object(properties: [("bundle_id", stringType)])
            ),
            ToolSchema(
                name: "focus_window",
                description: "Focus an existing window and verify it became the focused window.",
                parameters: object(properties: [("window_ref", stringType)], required: ["window_ref"])
            ),
            ToolSchema(
                name: "arrange_window",
                description: "Move or resize a window and verify the resulting bounds.",
                parameters: object(properties: [
                    ("window_ref", stringType),
                    ("x", integerType),
                    ("y", integerType),
                    ("width", integerType),
                    ("height", integerType),
                ], required: ["window_ref", "x", "y", "width", "height"])
            ),
            ToolSchema(
                name: "inspect_selection",
                description: "Read the active editor's current selection and text inside the scoped window.",
                parameters: object(properties: [("window_ref", stringType)], required: ["window_ref"])
            ),
            ToolSchema(
                name: "select_menu",
                description: "Choose a named menu path in the scoped app and verify the menu item was enabled.",
                parameters: object(properties: [
                    ("window_ref", stringType),
                    ("path", .object(["type": "ARRAY", "items": stringType])),
                ], required: ["window_ref", "path"])
            ),
            ToolSchema(
                name: "shortcut",
                description: "Send a scoped keyboard shortcut after rechecking the focused target. Prefer select_menu when the shortcut depends on keyboard layout.",
                parameters: object(properties: [
                    ("window_ref", stringType),
                    ("keys", .object(["type": "ARRAY", "items": stringType])),
                ], required: ["window_ref", "keys"])
            ),
            ToolSchema(
                name: "hover",
                description: "Move the pointer over a target and verify the resulting state.",
                parameters: object(properties: [("target_ref", stringType)], required: ["target_ref"])
            ),
            ToolSchema(
                name: "click",
                description: "Click a target in the scoped window. Validates both target and window immediately before input.",
                parameters: object(properties: [
                    ("target_ref", stringType),
                    ("button", stringType),
                    ("count", integerType),
                ], required: ["target_ref"])
            ),
            ToolSchema(
                name: "drag_between",
                description: "Drag from one target to another after validating both endpoints.",
                parameters: object(properties: [
                    ("source_ref", stringType),
                    ("destination_ref", stringType),
                ], required: ["source_ref", "destination_ref"])
            ),
            ToolSchema(
                name: "find_files",
                description: "Find files inside an authorized folder.",
                parameters: object(properties: [
                    ("root", stringType),
                    ("query", stringType),
                    ("limit", integerType),
                ], required: ["root", "query"])
            ),
            ToolSchema(
                name: "open_file",
                description: "Open a file in its default app and verify the intended window.",
                parameters: object(properties: [("path", stringType)], required: ["path"])
            ),
            ToolSchema(
                name: "save_as",
                description: "Save a document into a named folder. Checks aliases, collisions and unsaved changes and verifies by reopening.",
                parameters: object(properties: [
                    ("document_ref", stringType),
                    ("folder", stringType),
                    ("name", stringType),
                ], required: ["document_ref", "folder", "name"])
            ),
            ToolSchema(
                name: "reveal_file",
                description: "Reveal a file in Finder without modifying it.",
                parameters: object(properties: [("path", stringType)], required: ["path"])
            ),
            ToolSchema(
                name: "select_tab",
                description: "Select a browser tab and verify the selected origin.",
                parameters: object(properties: [
                    ("context_ref", stringType),
                    ("tab_ref", stringType),
                ], required: ["context_ref", "tab_ref"])
            ),
            ToolSchema(
                name: "inspect_download",
                description: "Inspect a browser download and verify the final file identity.",
                parameters: object(properties: [("download_ref", stringType)], required: ["download_ref"])
            ),
        ]
        var catalog: [String: ToolSchema] = [:]
        for schema in schemas {
            catalog[schema.name] = schema
        }
        schemas.removeAll()
        return catalog
    }()
}
