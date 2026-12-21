import Foundation

/// XCTest and Swift Testing are unusable under the Command Line Tools toolchain, so the
/// package ships a small executable runner that exits non-zero on any failure.
final class TestRecorder: @unchecked Sendable {
    private let lock = NSLock()
    private var failures: [String] = []

    func fail(_ message: String, file: String = #fileID, line: Int = #line) {
        lock.lock()
        failures.append("\(message) [\(file):\(line)]")
        lock.unlock()
    }

    func check(_ condition: Bool, _ message: String, file: String = #fileID, line: Int = #line) {
        if !condition { fail(message, file: file, line: line) }
    }

    func equal<T: Equatable>(_ actual: T, _ expected: T, _ message: String = "", file: String = #fileID, line: Int = #line) {
        if actual != expected {
            let prefix = message.isEmpty ? "" : "\(message): "
            fail("\(prefix)expected \(expected), got \(actual)", file: file, line: line)
        }
    }

    var failureMessages: [String] {
        lock.lock()
        defer { lock.unlock() }
        return failures
    }
}

struct TestDefinition: Sendable {
    let name: String
    let body: @Sendable (TestRecorder) async throws -> Void
}

enum TestPaths {
    static let repoRoot: URL = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent()
        .deletingLastPathComponent()
        .deletingLastPathComponent()
        .deletingLastPathComponent()
    static let macosRoot = repoRoot.appendingPathComponent("macos")
    static let contracts = macosRoot.appendingPathComponent("contracts")
    static let fixtures = contracts.appendingPathComponent("fixtures")
    static let schemas = contracts.appendingPathComponent("schemas")
    static let androidDeclarations = repoRoot.appendingPathComponent("app/src/main/kotlin/com/maxos/app/agent/ToolDeclarations.kt")

    static func fixture(_ name: String) throws -> Data {
        try Data(contentsOf: fixtures.appendingPathComponent(name))
    }

    static func schema(_ name: String) throws -> Data {
        try Data(contentsOf: schemas.appendingPathComponent(name))
    }
}

enum TestCatalog {
    static let all: [TestDefinition] =
        StaleTargetTests.tests
        + LeaseTests.tests
        + ElementIndexTests.tests
        + ManifestTests.tests
        + PromptTests.tests
        + CapabilityTests.tests
        + CoordinateTests.tests
        + HighlightTests.tests
        + AuthorizationTests.tests
        + SessionTests.tests
        + ModelConnectionTests.tests
        + ContractFixtureTests.tests
}
