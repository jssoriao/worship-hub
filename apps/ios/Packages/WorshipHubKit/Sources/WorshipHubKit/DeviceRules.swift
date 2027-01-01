import Foundation
/// The id of a song on this device: `dev_` and 24 characters of 0-9 a-z. A character loop, not a regex (a regex `$` accepts a
/// trailing newline). Anything else is never a folder name, never a path and never sent to the server.
public struct DeviceID: Sendable, Hashable, CustomStringConvertible {
  public static let prefix = "dev_"
  public let value: String
  public var description: String { value }
  public init?(_ text: String) {
    guard Self.isValid(text) else { return nil }
    value = text
  }
  public static func isValid(_ text: String) -> Bool {
    let bytes = Array(text.utf8)
    guard bytes.count == 28, bytes.starts(with: Array(prefix.utf8)) else { return false }
    return bytes.dropFirst(4).allSatisfy { ($0 >= 0x30 && $0 <= 0x39) || ($0 >= 0x61 && $0 <= 0x7A) }
  }
  /// Broader on purpose: anything that starts like a device id is refused by the network code.
  public static func looksLikeDevice(_ text: String) -> Bool { text.hasPrefix(prefix) }
  static func make() -> DeviceID {
    let alphabet = Array("0123456789abcdefghijklmnopqrstuvwxyz")
    return DeviceID(prefix + String((0..<24).map { _ in alphabet.randomElement()! }))!
  }
}
/// Display strings that came from files or from typing (titles, artists, stem and group names): one cleaning rule.
public enum DisplayName {
  public static let maxClusters = 100
  public static let maxBytes = 255
  /// NFC; control, format, bidi and zero-width characters removed; whitespace collapsed and trimmed; at most 100 grapheme
  /// clusters and 255 UTF-8 bytes. Empty stays empty (the caller picks the fallback).
  public static func clean(_ text: String) -> String {
    // format characters (zero-width, bidi) are removed outright, not turned into spaces
    let kept = text.precomposedStringWithCanonicalMapping.unicodeScalars.filter { $0.properties.generalCategory != .format }
    var spaced = String.UnicodeScalarView()
    for scalar in kept {
      switch scalar.properties.generalCategory {
      case .control, .lineSeparator, .paragraphSeparator: spaced.append(" ")
      default: spaced.append(scalar)
      }
    }
    var result = String(spaced).split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
    if result.count > maxClusters { result = String(result.prefix(maxClusters)) }
    while result.utf8.count > maxBytes { result.removeLast() }
    return result.trimmingCharacters(in: .whitespaces)
  }
  public static func clean(_ text: String, fallback: String) -> String {
    let result = clean(text)
    return result.isEmpty ? fallback : result
  }
}
/// Caps for one import. Injectable so tests use tiny ones.
public struct ImportLimits: Sendable {
  public var maxStems = 64
  public var maxEntries = 5_000
  public var maxChartBytes = 512 * 1024
  public var chartScanBudget = 1024 * 1024
  public var maxStemBytes: Int64 = 2_000_000_000
  public var maxSongBytes: Int64 = 8_000_000_000
  public var maxZipBytes: Int64 = 4_000_000_000
  /// free space that must stay after the import
  public var spare: Int64 = 1_000_000_000
  public init() {}
  public static let standard = ImportLimits()
}
/// What an import left out, in words and counts only (no names).
public struct ImportReport: Sendable, Equatable {
  public var skipped = 0
  public var warnings: [String] = []
  public var chartTaken = false
  public var beatsTaken = false
  public var chordsTaken = false
  public init(skipped: Int = 0, warnings: [String] = [], chartTaken: Bool = false, beatsTaken: Bool = false, chordsTaken: Bool = false) {
    self.skipped = skipped
    self.warnings = warnings
    self.chartTaken = chartTaken
    self.beatsTaken = beatsTaken
    self.chordsTaken = chordsTaken
  }
  public var line: String? { skipped > 0 ? "\(skipped) file\(skipped == 1 ? "" : "s") weren't imported" : nil }
}
/// Why an import or a change was refused, in words a person can be shown.
public enum ImportError: Error, LocalizedError, Equatable {
  case noAudio, tooManyFiles, tooManyStems, tooBig, noSpace, freeSpaceUnknown, icloud, password, unsupportedZip, damagedZip
  case notTextChart, damaged, busy, cancelled, changed, notFound, badTitle
  public var errorDescription: String? {
    switch self {
    case .noAudio: "No audio files there (WAV, MP3, M4A)."
    case .tooManyFiles: "That folder or zip has too many files. Pick just one song's stems."
    case .tooManyStems: "That has more than 64 audio files. Pick one song's stems."
    case .tooBig: "That song is too big for this device."
    case .noSpace: "There isn't enough free space on this device."
    case .freeSpaceUnknown: "Couldn't check free space."
    case .icloud: "Some files are still in iCloud. Open Files and download them first."
    case .password: "This zip is password protected."
    case .unsupportedZip: "This zip is too big or uses a format Worship Hub can't open. Unzip it in Files and import the folder."
    case .damagedZip: "This zip looks damaged."
    case .notTextChart: "That isn't a text chart. Export it as plain text, or paste the words and chords."
    case .damaged: "Can't open this song."
    case .busy: "One import at a time."
    case .cancelled: "Import cancelled."
    case .changed: "A file changed while it was being copied. Try again."
    case .notFound: "This song is no longer on this device."
    case .badTitle: "The title can't be empty."
    }
  }
}
/// Which library's answers an async loader may still write. A value type: capture it before the first `await`, ask
/// `isCurrent` after. Every library switch (device, church, another church, sign-in, sign-out) calls `advance()`.
public struct LibraryToken: Sendable, Equatable {
  public private(set) var generation = 0
  public init() {}
  public mutating func advance() { generation += 1 }
  public func isCurrent(_ captured: LibraryToken) -> Bool { captured.generation == generation }
}
/// Which of the app's libraries is on screen.
public enum LibraryContext: Sendable, Equatable, Hashable {
  case device
  case church(String)
}
extension Song {
  /// A song of this device's library (not of a church).
  public var isOnDevice: Bool { DeviceID.isValid(id) }
}
/// When a library switch must ask "Stop playing?": a song is open and it does not belong to the library being opened.
public enum SwitchPolicy {
  /// `open`: the library of the open song (nil: no song open). `destination`: the library about to be shown (nil: signing in,
  /// which always closes an open device song).
  public static func needsPrompt(open: LibraryContext?, destination: LibraryContext?) -> Bool {
    guard let open else { return false }
    guard let destination else { return true }
    return open != destination
  }
}
/// Where an answer about a church may be saved: the church and the library token captured before the request. Written only if
/// both still hold when the answer arrives, so a slow answer never lands under another church's name.
public struct ChurchScope: Sendable, Equatable {
  public let church: String
  public let token: LibraryToken
  public init(church: String, token: LibraryToken) {
    self.church = church
    self.token = token
  }
  public func key(_ name: String) -> String { "\(church)/\(name)" }
  /// still the same church, in the same library generation
  public func holds(church current: String?, token now: LibraryToken) -> Bool { current == church && now.isCurrent(token) }
}
