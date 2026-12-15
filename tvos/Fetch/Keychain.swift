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

    /// The kit reads a value back after writing it, so a write that didn't take is seen there.
    func write(key: String, value: String?) {
        guard let value, let data = value.data(using: .utf8) else {
            let status = SecItemDelete(base(key) as CFDictionary)
            if status != errSecSuccess && status != errSecItemNotFound {
                NSLog("Fetch: couldn't remove \(key) from the Keychain (\(status))")
            }
            return
        }
        // Replaced in place, so a failed write never loses the value already there.
        let update = SecItemUpdate(base(key) as CFDictionary, [kSecValueData as String: data] as CFDictionary)
        if update == errSecSuccess { return }
        var item = base(key)
        item[kSecValueData as String] = data
        item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let status = SecItemAdd(item as CFDictionary, nil)
        if status != errSecSuccess {
            NSLog("Fetch: couldn't save \(key) in the Keychain (\(status))")
        }
    }

    private func base(_ key: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key,
        ]
    }
}
