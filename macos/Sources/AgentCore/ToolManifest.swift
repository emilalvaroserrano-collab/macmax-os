import Foundation

public enum ToolDisposition: String, Codable, Equatable, Sendable, CaseIterable {
    case port
    case adapt
    case replace
    case `new`
    case `defer`
    case exclude
    case retire
}

public struct ToolManifestEntry: Codable, Equatable, Sendable {
    public let sourceName: String
    public let disposition: ToolDisposition
    public let macName: String?
    public let handler: String?
    public let permission: String
    public let risk: String
    public let testID: String?
    public let enabled: Bool
    public let macSchema: String?
    public let note: String?

    public var isNonExecutableDisposition: Bool {
        disposition == .defer || disposition == .exclude || disposition == .retire
    }

    public var isNative: Bool { sourceName.hasPrefix("mac:") }
}

public struct ToolManifest: Codable, Equatable, Sendable {
    public let version: Int
    public let source: String
    public let sourceCommit: String
    public let sourceDeclarationCount: Int
    public let note: String?
    public let tools: [ToolManifestEntry]

    public static func bundled() throws -> ToolManifest {
        try JSONDecoder().decode(ToolManifest.self, from: Data(ToolManifestData.json.utf8))
    }

    public var sourceDeclarations: [ToolManifestEntry] {
        tools.filter { !$0.isNative }
    }

    public var nativeTools: [ToolManifestEntry] {
        tools.filter(\.isNative)
    }

    public func entry(macName name: String) -> ToolManifestEntry? {
        tools.first { $0.macName == name }
    }

    public func entry(sourceName name: String) -> ToolManifestEntry? {
        tools.first { $0.sourceName == name }
    }
}

public enum ToolManifestError: Error, Equatable, CustomStringConvertible {
    case duplicateSourceName(String)
    case missingDisposition(String)
    case executableNonExecutableDisposition(String, ToolDisposition)
    case enabledWithoutHandler(String)
    case enabledWithoutMacName(String)
    case enabledWithoutSchema(String)
    case schemaNotInCatalog(String, String)
    case missingHandlerForDisposition(String, ToolDisposition)
    case sourceCountMismatch(expected: Int, actual: Int)
    case sourceNamesMismatch(missing: [String], extra: [String])
    case missingSchemaName(String)

    public var description: String {
        switch self {
        case let .duplicateSourceName(name): return "Duplicate manifest source name: \(name)"
        case let .missingDisposition(name): return "Missing disposition: \(name)"
        case let .executableNonExecutableDisposition(name, disposition):
            return "\(name) has \(disposition.rawValue) disposition and must not be executable"
        case let .enabledWithoutHandler(name): return "Enabled tool without handler: \(name)"
        case let .enabledWithoutMacName(name): return "Enabled tool without Mac name: \(name)"
        case let .enabledWithoutSchema(name): return "Enabled tool without schema: \(name)"
        case let .schemaNotInCatalog(name, key): return "Tool \(name) references schema \(key) missing from the catalog"
        case let .missingHandlerForDisposition(name, disposition):
            return "Tool \(name) is \(disposition.rawValue) but has no planned handler"
        case let .sourceCountMismatch(expected, actual):
            return "Manifest sourceDeclarationCount=\(expected) but has \(actual) Android declarations"
        case let .sourceNamesMismatch(missing, extra):
            return "Manifest/source declarations differ; missing=\(missing) extra=\(extra)"
        case let .missingSchemaName(name): return "Schema entry has no name: \(name)"
        }
    }
}

public enum ToolManifestValidator {
    public static func validate(
        _ manifest: ToolManifest,
        schemas: [String: ToolSchema] = MacToolSchemas.catalog,
        sourceNames expectedSourceNames: [String]? = nil
    ) throws {
        var seen = Set<String>()
        for entry in manifest.tools {
            guard seen.insert(entry.sourceName).inserted else {
                throw ToolManifestError.duplicateSourceName(entry.sourceName)
            }
            if entry.isNative {
                guard entry.disposition == .new else {
                    throw ToolManifestError.missingDisposition(entry.sourceName)
                }
            }
            if entry.isNonExecutableDisposition && entry.enabled {
                throw ToolManifestError.executableNonExecutableDisposition(entry.sourceName, entry.disposition)
            }
            if entry.enabled {
                guard let macName = entry.macName, !macName.isEmpty else {
                    throw ToolManifestError.enabledWithoutMacName(entry.sourceName)
                }
                guard let handler = entry.handler, !handler.isEmpty else {
                    throw ToolManifestError.enabledWithoutHandler(entry.sourceName)
                }
                guard let schemaKey = entry.macSchema, !schemaKey.isEmpty else {
                    throw ToolManifestError.enabledWithoutSchema(entry.sourceName)
                }
                guard schemas[schemaKey] != nil else {
                    throw ToolManifestError.schemaNotInCatalog(entry.sourceName, schemaKey)
                }
            }
            if !entry.isNonExecutableDisposition && !entry.isNative {
                guard let handler = entry.handler, !handler.isEmpty else {
                    throw ToolManifestError.missingHandlerForDisposition(entry.sourceName, entry.disposition)
                }
            }
        }
        let declarations = manifest.sourceDeclarations
        guard declarations.count == manifest.sourceDeclarationCount else {
            throw ToolManifestError.sourceCountMismatch(expected: manifest.sourceDeclarationCount, actual: declarations.count)
        }
        if let expectedSourceNames {
            let actual = Set(declarations.map(\.sourceName))
            let expected = Set(expectedSourceNames)
            if actual != expected {
                let missing = expected.subtracting(actual).sorted()
                let extra = actual.subtracting(expected).sorted()
                throw ToolManifestError.sourceNamesMismatch(missing: missing, extra: extra)
            }
        }
    }
}
