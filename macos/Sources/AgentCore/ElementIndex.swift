import Foundation

public struct ResolvedTarget: Equatable, Sendable {
    public let element: ObservedElement
    public let fingerprint: String

    public init(element: ObservedElement) {
        self.element = element
        self.fingerprint = element.fingerprint
    }
}

/// Resolves model-supplied queries only inside one observation. Ambiguity is always an error.
public struct ElementIndex: Sendable {
    public let observationID: ObservationID
    public let window: WindowIdentity?
    public let elements: [ObservedElement]

    public init(_ observation: Observation) {
        self.observationID = observation.id
        self.window = observation.window ?? observation.focusedWindow
        self.elements = observation.elements
    }

    public func resolve(_ query: TargetQuery) throws -> ResolvedTarget {
        if let ref = query.ref {
            if let element = elements.first(where: { $0.ref == ref }) {
                if element.secure && !query.allowSecure {
                    throw ElementResolutionError.notFound(query)
                }
                return ResolvedTarget(element: element)
            }
            let prefix = ref.rawValue.split(separator: "#", maxSplits: 1).first.map(String.init)
            if let prefix, prefix != observationID.rawValue {
                throw ElementResolutionError.staleObservation(expected: observationID, received: ObservationID(prefix))
            }
            throw ElementResolutionError.staleObservation(expected: observationID, received: nil)
        }

        var candidates = elements.filter { matches($0, query) }
        if query.requireEnabled {
            candidates = candidates.filter { $0.enabled }
        }
        if !query.allowSecure {
            candidates = candidates.filter { !$0.secure }
        }

        if let index = query.index {
            guard candidates.indices.contains(index) else {
                throw ElementResolutionError.notFound(query)
            }
            return ResolvedTarget(element: candidates[index])
        }

        switch candidates.count {
        case 0:
            throw ElementResolutionError.notFound(query)
        case 1:
            return ResolvedTarget(element: candidates[0])
        default:
            throw ElementResolutionError.ambiguous(candidates.map(\.ref))
        }
    }

    private func matches(_ element: ObservedElement, _ query: TargetQuery) -> Bool {
        if let role = query.role, !role.isEmpty {
            if element.role.caseInsensitiveCompare(role) != .orderedSame { return false }
        }
        if let identifier = query.identifier, !identifier.isEmpty {
            if element.identifier != identifier { return false }
        }
        if let label = query.label, !label.isEmpty {
            let normalized = label.trimmingCharacters(in: .whitespacesAndNewlines)
            let elementLabel = element.label?.trimmingCharacters(in: .whitespacesAndNewlines)
            let elementValue = element.value?.trimmingCharacters(in: .whitespacesAndNewlines)
            let labelMatch = elementLabel?.caseInsensitiveCompare(normalized) == .orderedSame
            let valueMatch = elementValue?.caseInsensitiveCompare(normalized) == .orderedSame
            if !labelMatch && !valueMatch { return false }
        }
        for token in query.ancestry where !token.isEmpty {
            let found = element.ancestry.contains { entry in
                entry.role.caseInsensitiveCompare(token) == .orderedSame
                    || entry.label?.caseInsensitiveCompare(token) == .orderedSame
                    || entry.identifier?.caseInsensitiveCompare(token) == .orderedSame
            }
            if !found { return false }
        }
        if query.ref == nil && query.role == nil && query.identifier == nil && query.label == nil && query.ancestry.isEmpty {
            return false
        }
        return true
    }
}
