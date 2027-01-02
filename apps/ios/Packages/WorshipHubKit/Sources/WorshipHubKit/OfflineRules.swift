import Foundation
/// The keys the app's saved answers use. One place, so what a screen writes and what Storage and the offline switch read cannot drift.
public enum SavedKey {
  /// the answer names under a church (`ChurchScope.key(name)` is `"<church>/<name>"`)
  public static let songs = "songs"
  public static let services = "services"
  public static let next = "next"
  /// whether the person may plan services in the church (a Bool)
  public static let planServices = "permission.service.plan"
  public static func service(_ id: String) -> String { "service/\(id)" }
  public static func songs(church: String) -> String { "\(church)/\(songs)" }
  public static func prefix(church: String) -> String { "\(church)/" }
  public static let account = "account"
  public static let churches = "churches"
  public static let lease = "lease"
}
/// How long a church library may be opened with no word from the server. A church the person left is gone from the server's side
/// the moment they are removed; this bounds how long a phone that never goes online keeps its copies.
public struct SessionLease: Codable, Sendable, Equatable {
  /// 14 days since the server last confirmed the session
  public static let offlineChurchLimit: TimeInterval = 14 * 24 * 60 * 60
  /// when the server last answered that the session is alive
  public var confirmedAt: Date
  /// when the server says the session ends (as last reported)
  public var expiresAt: Date?
  public init(confirmedAt: Date, expiresAt: Date? = nil) {
    self.confirmedAt = confirmedAt
    self.expiresAt = expiresAt
  }
  /// The server just confirmed the session: the 14 days start again.
  public static func confirmed(_ account: Account, now: Date = Date()) -> SessionLease {
    SessionLease(confirmedAt: now, expiresAt: account.sessionExpiresAt)
  }
  /// Church libraries may open (offline) only while the last confirmation is under the limit old, the session's last known end has
  /// not passed, and the clock has not been set back before the confirmation.
  public func allowsChurches(now: Date = Date()) -> Bool {
    // a clock corrected by a few hours must not wipe the saved churches: only a clearly earlier clock is refused
    if now < confirmedAt.addingTimeInterval(-86_400) { return false }
    if now.timeIntervalSince(confirmedAt) >= Self.offlineChurchLimit { return false }
    if let expiresAt, now >= expiresAt { return false }
    return true
  }
}
/// What a start does, from what is stored and what the server said.
public enum StartPlan: Sendable, Equatable {
  /// the saved church, refreshed (the server confirmed the session)
  case showChurch
  /// the server confirmed the session but the account has no church yet
  case picker
  /// the session ended: forget it, show this device's songs
  case signOut
  /// no word from the server: the saved church
  case showSavedChurch
  /// no word from the server and nothing saved: this device's songs, the session kept, the offline note shown
  case showDevice
  /// no word from the server for too long (or the session's end passed): church data goes, this device's songs open
  case lapse
  public enum Outcome: Sendable, Equatable { case confirmed(hasChurch: Bool), ended, unreachable }
  public static func decide(hasSavedChurch: Bool, leaseAllows: Bool, outcome: Outcome) -> StartPlan {
    switch outcome {
    case .confirmed(let hasChurch): hasChurch ? .showChurch : .picker
    case .ended: .signOut
    case .unreachable: !leaseAllows ? .lapse : hasSavedChurch ? .showSavedChurch : .showDevice
    }
  }
}
/// Choosing a church when the server cannot be told.
public enum OfflineSwitch: Sendable, Equatable {
  /// show the saved church, and tell the server when it can be reached
  case switchLocally
  /// stay where the person is, and say why
  case refuse(String)
  /// not an offline matter (the error is shown as it is, or ends the session)
  case propagate
  /// the 14 days are over: church data goes
  case lapse
  public static func nothingSaved(_ churchName: String) -> String { "Nothing saved for \(churchName) yet. Connect once to open it." }
  public static func plan(churchName: String, hasSavedSongs: Bool, leaseAllows: Bool, error: Error) -> OfflineSwitch {
    guard error.isUnreachable else { return .propagate }
    if !leaseAllows { return .lapse }
    return hasSavedSongs ? .switchLocally : .refuse(nothingSaved(churchName))
  }
  /// Returning to the church already on the account with no signal: its saved list must exist, else the message (nil = go ahead).
  public static func returnRefusal(churchName: String, hasSavedSongs: Bool, offline: Bool) -> String? {
    offline && !hasSavedSongs ? nothingSaved(churchName) : nil
  }
  /// Whether the person was removed from the church (the server said so when it was told).
  public static func wasRemoved(_ error: Error) -> Bool { error.apiError == .notInChurch }
}
