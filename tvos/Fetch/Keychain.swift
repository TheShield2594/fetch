import FetchShared
import Foundation
import Security

/// The kit's secrets (the sign-in to the Fetch website and profile tokens) in the Keychain,
/// readable only on this Apple TV once it has been unlocked after starting up.
final class Keychain: NSObject, SecretStore {
    private let service = "com.fetch.tv.website"

    func read(key: String) -> String? {
        var query = base(key)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: AnyObject?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    func write(key: String, value: String?) {
        SecItemDelete(base(key) as CFDictionary)
        guard let value, let data = value.data(using: .utf8) else { return }
        var item = base(key)
        item[kSecValueData as String] = data
        item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(item as CFDictionary, nil)
    }

    private func base(_ key: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key,
        ]
    }
}
