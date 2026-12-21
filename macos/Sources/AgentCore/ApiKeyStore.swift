import Foundation
import Security

public enum ApiKeyValidationError: Error, LocalizedError, Equatable, Sendable {
    case empty
    case invalidCharacters

    public var errorDescription: String? {
        switch self {
        case .empty:
            return "Enter a service API key first."
        case .invalidCharacters:
            return "That key contains spaces or unsupported characters."
        }
    }
}

public enum ApiKey {
    public static func normalize(_ raw: String) throws -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { throw ApiKeyValidationError.empty }
        guard trimmed.unicodeScalars.allSatisfy({ $0.value > 0x20 && $0.value < 0x7F }) else {
            throw ApiKeyValidationError.invalidCharacters
        }
        return trimmed
    }
}

public protocol ApiKeyStore: Sendable {
    func loadKey() throws -> String?
    func saveKey(_ key: String) throws
    func deleteKey() throws
}

public struct KeychainError: Error, LocalizedError, Equatable, Sendable {
    public let status: Int32

    public init(status: Int32) {
        self.status = status
    }

    public var errorDescription: String? {
        if let message = SecCopyErrorMessageString(status, nil) as String? {
            return "Keychain error: \(message)"
        }
        return "Keychain error \(status)."
    }
}

/// Generic-password item in the macOS Keychain. The key never leaves this process except as
/// the `x-goog-api-key` request header.
public final class KeychainApiKeyStore: ApiKeyStore, @unchecked Sendable {
    public static let defaultService = "com.maxos.mac.model"
    public static let defaultAccount = "api-key"

    private let service: String
    private let account: String

    public init(service: String = KeychainApiKeyStore.defaultService, account: String = KeychainApiKeyStore.defaultAccount) {
        self.service = service
        self.account = account
    }

    private var baseQuery: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
    }

    public func loadKey() throws -> String? {
        var query = baseQuery
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw KeychainError(status: status) }
        guard let data = item as? Data, let text = String(data: data, encoding: .utf8) else {
            throw KeychainError(status: errSecDecode)
        }
        return try ApiKey.normalize(text)
    }

    public func saveKey(_ key: String) throws {
        let normalized = try ApiKey.normalize(key)
        let data = Data(normalized.utf8)
        let update: [String: Any] = [kSecValueData as String: data]
        let updateStatus = SecItemUpdate(baseQuery as CFDictionary, update as CFDictionary)
        if updateStatus == errSecSuccess { return }
        if updateStatus == errSecItemNotFound {
            var add = baseQuery
            add[kSecValueData as String] = data
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
            let addStatus = SecItemAdd(add as CFDictionary, nil)
            guard addStatus == errSecSuccess else { throw KeychainError(status: addStatus) }
            return
        }
        throw KeychainError(status: updateStatus)
    }

    public func deleteKey() throws {
        let status = SecItemDelete(baseQuery as CFDictionary)
        if status == errSecSuccess || status == errSecItemNotFound { return }
        throw KeychainError(status: status)
    }
}
