// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "MaxOS",
    platforms: [.macOS(.v14)],
    products: [
        .library(name: "AgentCore", targets: ["AgentCore"]),
        .library(name: "MacTools", targets: ["MacTools"]),
        .executable(name: "MaxOS", targets: ["MaxOS"]),
        .executable(name: "MaxOSTests", targets: ["MaxOSTests"]),
    ],
    targets: [
        .target(
            name: "AgentCore",
            path: "Sources/AgentCore",
            swiftSettings: [.swiftLanguageMode(.v5)]
        ),
        .target(
            name: "MacTools",
            dependencies: ["AgentCore"],
            path: "Sources/MacTools",
            swiftSettings: [.swiftLanguageMode(.v5)]
        ),
        .executableTarget(
            name: "MaxOS",
            dependencies: ["AgentCore", "MacTools"],
            path: "Sources/MaxOS",
            swiftSettings: [.swiftLanguageMode(.v5)]
        ),
        .executableTarget(
            name: "MaxOSTests",
            dependencies: ["AgentCore", "MacTools"],
            path: "Tests/MaxOSTests",
            swiftSettings: [.swiftLanguageMode(.v5)]
        ),
    ],
    swiftLanguageModes: [.v5]
)
