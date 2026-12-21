import Foundation

public protocol ToolHandler: Sendable {
    func handle(_ call: ToolCall) async -> ToolResult
}

public struct ClosureToolHandler: ToolHandler {
    private let body: @Sendable (ToolCall) async -> ToolResult

    public init(_ body: @escaping @Sendable (ToolCall) async -> ToolResult) {
        self.body = body
    }

    public func handle(_ call: ToolCall) async -> ToolResult {
        await body(call)
    }
}

/// Model-facing registry. Only enabled manifest entries with schemas and handlers can dispatch.
public final class ToolRegistry: @unchecked Sendable {
    public let manifest: ToolManifest
    public let schemas: [String: ToolSchema]
    private let handlers: [String: ToolHandler]
    private let entriesByMacName: [String: ToolManifestEntry]

    public init(
        manifest: ToolManifest,
        handlers: [String: ToolHandler],
        schemas: [String: ToolSchema] = MacToolSchemas.catalog
    ) throws {
        try ToolManifestValidator.validate(manifest, schemas: schemas)
        var enabledEntries: [String: ToolManifestEntry] = [:]
        for entry in manifest.tools where entry.enabled {
            guard let macName = entry.macName else {
                throw ToolManifestError.enabledWithoutMacName(entry.sourceName)
            }
            guard let handlerName = entry.handler, !handlerName.isEmpty else {
                throw ToolManifestError.enabledWithoutHandler(entry.sourceName)
            }
            guard handlers[macName] != nil else {
                throw ToolManifestError.enabledWithoutHandler(entry.sourceName)
            }
            guard let schemaKey = entry.macSchema, schemas[schemaKey] != nil else {
                throw ToolManifestError.schemaNotInCatalog(entry.sourceName, entry.macSchema ?? "")
            }
            enabledEntries[macName] = entry
        }
        for (key, schema) in schemas where schema.name != key {
            throw ToolManifestError.missingSchemaName(key)
        }
        self.manifest = manifest
        self.schemas = schemas
        self.handlers = handlers
        self.entriesByMacName = Dictionary(manifest.tools.compactMap { entry in
            guard let macName = entry.macName else { return nil }
            return (macName, entry)
        }, uniquingKeysWith: { existing, candidate in
            if existing.enabled != candidate.enabled { return existing.enabled ? existing : candidate }
            if existing.disposition == .new { return existing }
            return candidate
        })
    }

    /// Only enabled tools with a verified schema are exposed to the model.
    public func declarations() -> [ToolSchema] {
        manifest.tools.compactMap { entry in
            guard entry.enabled, let schemaKey = entry.macSchema else { return nil }
            return schemas[schemaKey]
        }
    }

    public func enabledToolNames() -> [String] {
        manifest.tools.filter(\.enabled).compactMap(\.macName)
    }

    public func dispatch(_ call: ToolCall) async -> ToolResult {
        guard let entry = entriesByMacName[call.name] else {
            return .blocked("Unknown tool: \(call.name).", reason: "unknown_tool")
        }
        guard entry.enabled else {
            return .blocked("Tool \(call.name) is not enabled in this build.", reason: "tool_not_enabled")
        }
        guard let handler = handlers[call.name] else {
            return .blocked("Tool \(call.name) has no handler.", reason: "no_handler")
        }
        return await handler.handle(call)
    }
}
