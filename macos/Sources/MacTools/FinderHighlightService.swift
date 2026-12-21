import AgentCore
import ApplicationServices
import Foundation

/// Read-only Finder highlight for the first PR. Observes Finder's front window, resolves one
/// item and draws an overlay. It never focuses Finder, clicks, types or opens files.
@MainActor
public final class FinderHighlightService {
    public let observer: AXDesktopObserver
    public let overlay: HighlightOverlayController

    public init(observer: AXDesktopObserver, overlay: HighlightOverlayController) {
        self.observer = observer
        self.overlay = overlay
    }

    public func highlight(query: String, duration: TimeInterval = 4.0) async -> ToolResult {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            return .failed("Type the name of a Finder item to highlight.", reason: "empty_query")
        }
        guard AXIsProcessTrusted() else {
            return .blocked("Accessibility access is off. Enable it in Settings to read Finder.", reason: "accessibility_denied")
        }

        let observation: Observation
        do {
            observation = try await observer.observe(.application(bundleID: "com.apple.finder"))
        } catch {
            return .failed("No Finder window is open to highlight.", reason: "finder_window_missing")
        }

        let candidates = observation.elements.filter { element in
            guard let label = element.label, !element.secure else { return false }
            return label.localizedCaseInsensitiveContains(trimmed)
        }
        let exact = candidates.filter { $0.label?.caseInsensitiveCompare(trimmed) == .orderedSame }

        let selected: ObservedElement
        if exact.count == 1 {
            selected = exact[0]
        } else if exact.isEmpty && candidates.count == 1 {
            selected = candidates[0]
        } else if exact.isEmpty && candidates.isEmpty {
            return .failed("No Finder item matches “\(trimmed)”.", reason: "not_found")
        } else {
            let names = (exact.isEmpty ? candidates : exact).prefix(4).compactMap(\.label).joined(separator: ", ")
            return .failed("More than one Finder item matches “\(trimmed)” (\(names)). Type more of the name.", reason: "ambiguous", data: .object([
                "candidates": .array((exact.isEmpty ? candidates : exact).prefix(8).map { .string($0.label ?? "") }),
            ]))
        }

        guard !selected.bounds.isEmpty else {
            return .failed("“\(selected.label ?? trimmed)” has no visible bounds.", reason: "no_bounds")
        }
        overlay.show(
            HighlightGeometry(targetRect: selected.bounds, label: selected.label ?? trimmed),
            duration: duration,
            style: .outlineOnly
        )
        return .done(
            "Highlighted “\(selected.label ?? trimmed)” in Finder. Nothing was opened or changed.",
            data: .object([
                "mode": "show_me",
                "read_only": true,
                "target_label": .string(selected.label ?? trimmed),
                "bounds": .object([
                    "x": .number(selected.bounds.x),
                    "y": .number(selected.bounds.y),
                    "width": .number(selected.bounds.width),
                    "height": .number(selected.bounds.height),
                ]),
            ])
        )
    }
}
