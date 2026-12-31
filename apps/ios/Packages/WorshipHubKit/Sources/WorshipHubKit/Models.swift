import Foundation

/// The signed-in person, and the church their session is in now.
public struct Account: Sendable, Hashable, Codable {
  public let id: String
  public let name: String
  public let email: String
  /// `nil` until a church is chosen (a person in several churches starts in their earliest one).
  public let activeChurchId: String?
  /// when the server says the session ends (as last reported)
  public var sessionExpiresAt: Date?
  public init(id: String, name: String, email: String, activeChurchId: String?, sessionExpiresAt: Date? = nil) {
    self.id = id
    self.name = name
    self.email = email
    self.activeChurchId = activeChurchId
    self.sessionExpiresAt = sessionExpiresAt
  }
  /// the same person and church, whatever the session's expiry says
  public func isSame(as other: Account) -> Bool {
    id == other.id && name == other.name && email == other.email && activeChurchId == other.activeChurchId
  }
}

/// A church the person belongs to.
public struct Church: Sendable, Hashable, Identifiable, Codable {
  public let id: String
  public let name: String
  public let slug: String
}

/// A song of the active church.
public struct Song: Sendable, Hashable, Identifiable, Codable {
  public let id: String
  public let title: String
  public let artist: String?
  public let key: String?
  public let bpm: Double?
  public let meter: Int?
  /// `false` for a song that has a chart but no stems (yet).
  public let hasStems: Bool

  public init(id: String, title: String, artist: String? = nil, key: String? = nil, bpm: Double? = nil, meter: Int? = nil, hasStems: Bool = false) {
    self.id = id
    self.title = title
    self.artist = artist
    self.key = key
    self.bpm = bpm
    self.meter = meter
    self.hasStems = hasStems
  }
}

/// Why a call did not work, in words a person can be shown.
public enum APIError: Error, Equatable, Sendable, LocalizedError {
  /// The session has ended (signed out elsewhere, removed from the church, expired): sign in again.
  case signedOut
  /// The session has no church yet: choose one.
  case noActiveChurch
  case wrongCode
  case tooManyTries
  /// The server's own message (already written for people).
  case refused(String)
  case unexpected(status: Int)
  /// The person chose a church while offline and the server could not be told yet: nothing is asked of the server until it is.
  case churchNotSynced
  /// The server answered with something that is not the API's (a page from a proxy or captive portal).
  case unavailable
  /// The server says the person is no longer in the church they chose.
  case notInChurch

  public var errorDescription: String? {
    switch self {
    case .signedOut: "You're signed out. Sign in again."
    case .noActiveChurch: "Choose a church first."
    case .wrongCode: "That code is wrong, expired or already used. Check it, or ask for a new code."
    case .tooManyTries: "Too many tries. Wait a few minutes and try again."
    case .refused(let message): message
    case .churchNotSynced, .unavailable: "You're offline."
    case .notInChurch: "You're not in that church."
    case .unexpected(let status): "Something went wrong (HTTP \(status)). Try again."
    }
  }
}
