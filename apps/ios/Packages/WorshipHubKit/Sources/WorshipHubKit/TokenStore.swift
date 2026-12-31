import Foundation
import Security
import Synchronization

/// Where the session token lives between launches. The token is the session: whoever has it is signed in.
public protocol TokenStore: Sendable {
  func read() -> String?
  /// `nil` forgets the token (signed out).
  func save(_ token: String?)
}

/// The Keychain, on this device only (not in backups or iCloud Keychain), readable after the first unlock so playback in
/// the background can still call the API.
public final class KeychainTokenStore: TokenStore {
  private let service: String
  private let account = "session"

  public init(service: String = "dev.jssoriao.worshiphub") {
    self.service = service
  }

  private var query: [String: Any] {
    [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
  }

  public func read() -> String? {
    var found: AnyObject?
    var ask = query
    ask[kSecReturnData as String] = true
    ask[kSecMatchLimit as String] = kSecMatchLimitOne
    guard SecItemCopyMatching(ask as CFDictionary, &found) == errSecSuccess, let data = found as? Data else { return nil }
    // an item saved by an older build is moved to this device only, in place (nobody is signed out)
    SecItemUpdate(query as CFDictionary, [kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly] as CFDictionary)
    return String(data: data, encoding: .utf8)
  }

  public func save(_ token: String?) {
    SecItemDelete(query as CFDictionary)
    guard let token, let data = token.data(using: .utf8) else { return }
    var add = query
    add[kSecValueData as String] = data
    add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
    SecItemAdd(add as CFDictionary, nil)
  }
}

/// A token kept in memory only: tests and previews.
public final class MemoryTokenStore: TokenStore {
  private let value: Mutex<String?>

  public init(_ token: String? = nil) {
    value = Mutex(token)
  }

  public func read() -> String? { value.withLock { $0 } }
  public func save(_ token: String?) { value.withLock { $0 = token } }
}
