import Foundation
import OpenAPIRuntime

/// What the app keeps of the API's small answers (the song list, services, charts, stem manifests), so a screen shows at
/// once, also with no network, and is refreshed quietly. Kept in Application Support (the system does not clear it), one
/// file per answer. Song files keep the server's ETag, so a refresh that finds nothing new downloads nothing (304).
public actor SavedStore {
  public struct Entry: Codable, Sendable {
    public let data: Data
    public let etag: String?
    public let savedAt: Date
  }

  private let root: URL

  public init(root: URL? = nil) {
    self.root = root ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("saved", isDirectory: true)
  }

  private func place(_ key: String) -> URL {
    let safe = key.replacingOccurrences(of: "/", with: "__").replacingOccurrences(of: ":", with: "_")
    return root.appendingPathComponent(safe + ".plist")
  }

  public func entry(_ key: String) -> Entry? {
    guard let data = try? Data(contentsOf: place(key)) else { return nil }
    return try? PropertyListDecoder().decode(Entry.self, from: data)
  }

  public func value<T: Decodable & Sendable>(_ type: T.Type, _ key: String) -> T? {
    entry(key).flatMap { try? JSONDecoder().decode(T.self, from: $0.data) }
  }

  public func save(_ data: Data, etag: String? = nil, for key: String) {
    try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    // church answers (charts, analysis, lists) stay on this phone: not in backups
    var folder = root
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    try? folder.setResourceValues(values)
    let entry = Entry(data: data, etag: etag, savedAt: Date())
    if let encoded = try? PropertyListEncoder().encode(entry) { try? encoded.write(to: place(key), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
  }

  public func save<T: Encodable & Sendable>(_ value: T, for key: String) {
    if let data = try? JSONEncoder().encode(value) { save(data, for: key) }
  }

  /// When an answer was saved (nil: never).
  public func savedAt(_ key: String) -> Date? { entry(key)?.savedAt }

  public func remove(_ key: String) { try? FileManager.default.removeItem(at: place(key)) }

  /// Every saved answer of one church (`"<church>/..."`), gone. Song files (kept by song id) and other churches stay.
  public func removeChurch(_ churchId: String) {
    let prefix = place(SavedKey.prefix(church: churchId)).lastPathComponent.replacingOccurrences(of: ".plist", with: "")
    for name in (try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? [] where name.hasPrefix(prefix) {
      try? FileManager.default.removeItem(at: root.appendingPathComponent(name))
    }
  }
  public func removeAll() { try? FileManager.default.removeItem(at: root) }

  /// Every song title in the saved song list of every church kept on this device (by song id), whatever the screen shows.
  public func savedSongTitles() -> [String: String] {
    var titles: [String: String] = [:]
    for name in (try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? [] where name.hasSuffix("__songs.plist") && !name.hasPrefix("song__") {
      let key = String(name.dropLast(6)).replacingOccurrences(of: "__", with: "/")
      for song in value([Song].self, key) ?? [] { titles[song.id] = song.title }
    }
    return titles
  }
  /// The churches (ids) whose saved song list holds each song id: a song two churches share appears under both.
  public func savedSongChurches() -> [String: [String]] {
    var found: [String: [String]] = [:]
    for name in (try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? [] where name.hasSuffix("__songs.plist") && !name.hasPrefix("song__") {
      let key = String(name.dropLast(6)).replacingOccurrences(of: "__", with: "/")
      guard let church = key.split(separator: "/").first.map(String.init) else { continue }
      for song in value([Song].self, key) ?? [] where !(found[song.id]?.contains(church) ?? false) { found[song.id, default: []].append(church) }
    }
    return found
  }
  /// A saved song file, for the storage screen.
  public struct SavedFile: Sendable, Hashable {
    public let path: String
    public let bytes: Int64
    public let savedAt: Date
  }

  /// Every saved song file, by song.
  public func songFiles() -> [String: [SavedFile]] {
    let names = (try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? []
    var found: [String: [SavedFile]] = [:]
    for name in names where name.hasPrefix("song__") && name.hasSuffix(".plist") {
      let key = String(name.dropLast(6)).replacingOccurrences(of: "__", with: "/")
      let parts = key.split(separator: "/", maxSplits: 2).map(String.init)
      guard parts.count == 3, let entry = entry(key) else { continue }
      found[parts[1], default: []].append(SavedFile(path: parts[2], bytes: Int64(entry.data.count), savedAt: entry.savedAt))
    }
    return found
  }

  /// One song's saved files, gone.
  public func removeFiles(of songId: String) {
    for file in songFiles()[songId] ?? [] { remove(Self.fileKey(songId, file.path)) }
  }

  /// The key a song file is saved under.
  public static func fileKey(_ songId: String, _ path: String) -> String { "song/\(songId)/\(path)" }

  /// The saved copy of a song file, if any.
  public func file(_ songId: String, _ path: String) -> Data? { entry(Self.fileKey(songId, path))?.data }

  /// Asks the server for a song file with the saved copy's ETag and keeps what it answers: the current file (new or the
  /// saved one), or nil when the song has no such file any more (the saved copy goes too).
  /// `holds` (when given) says the library the file belongs to is still the one on screen: it is asked before the request and
  /// before anything is written or removed, so a church switch in between changes nothing.
  public func refreshFile(_ api: WorshipHub, _ songId: String, _ path: String, holds: (@Sendable () async -> Bool)? = nil) async throws -> Data? {
    try WorshipHub.refuseDeviceSong(songId)
    if let holds, !(await holds()) { throw CancellationError() }
    let key = Self.fileKey(songId, path)
    let saved = entry(key)
    let answer = try await api.songFile(songId, path, etag: saved?.etag)
    if let holds, !(await holds()) { throw CancellationError() }
    switch answer {
    case .fresh(let data, let etag):
      save(data, etag: etag, for: key)
      return data
    case .notModified:
      if let saved {
        // when it was last confirmed
        save(saved.data, etag: saved.etag, for: key)
        return saved.data
      }
      return try await refreshFileIgnoringETag(api, songId, path)
    case .missing:
      remove(key)
      return nil
    }
  }

  private func refreshFileIgnoringETag(_ api: WorshipHub, _ songId: String, _ path: String) async throws -> Data? {
    guard case .fresh(let data, let etag) = try await api.songFile(songId, path) else { return nil }
    save(data, etag: etag, for: Self.fileKey(songId, path))
    return data
  }
}

/// A song file asked for with the ETag of the saved copy.
public enum FileAnswer: Sendable {
  case fresh(Data, etag: String?)
  /// the saved copy is current
  case notModified
  /// the song has no such file
  case missing
}

extension WorshipHub {
  /// A song of this device's library is never asked for from the server.
  static func refuseDeviceSong(_ id: String) throws {
    if DeviceID.looksLikeDevice(id) { throw APIError.refused("This song is on this device only.") }
  }
  /// A file of a song (`chart.pro`, `analysis.json`, `stems/manifest.json`), downloaded only when it differs from `etag`.
  public func songFile(_ songId: String, _ path: String, etag: String? = nil) async throws -> FileAnswer {
    try Self.refuseDeviceSong(songId)
    // a church chosen offline is told to the server first: no file is asked for under the wrong church
    try await ensureChurch(reportRemoval: true)
    var request = fileRequest(baseURL.appendingPathComponent("api/songs/\(songId)/\(path)"))
    request.cachePolicy = .reloadIgnoringLocalCacheData
    if let etag { request.setValue(etag, forHTTPHeaderField: "If-None-Match") }
    let (data, response) = try await fetchFile(request)
    let status = response.statusCode
    switch status {
    case 200: return .fresh(data, etag: response.value(forHTTPHeaderField: "ETag"))
    case 304: return .notModified
    case 404: return .missing
    // only the API's own 401 ends the session: a portal's or proxy's page does not
    case 401: throw SessionVerdict.isJSON(response) ? signedOut() : APIError.unavailable
    case 409: throw APIError.noActiveChurch
    default: throw APIError.unexpected(status: status)
    }
  }
}

extension Error {
  /// The network is not there (or the server is not reachable): show what is saved and say little.
  public var isOffline: Bool {
    if let error = self as? ClientError { return error.underlyingError.isOffline }
    guard let error = self as? URLError else { return false }
    return [.notConnectedToInternet, .networkConnectionLost, .cannotFindHost, .cannotConnectToHost, .timedOut, .dataNotAllowed,
      .internationalRoamingOff, .dnsLookupFailed, .secureConnectionFailed, .cannotLoadFromNetwork, .badServerResponse,
      .cannotParseResponse, .resourceUnavailable, .callIsActive].contains(error.code)
  }

  /// What to show for it: short when offline.
  public var message: String {
    if isOffline || isUnreachable { return "Not saved yet. Connect once to open it." }
    if let error = self as? ClientError { return error.underlyingError.message }
    return localizedDescription
  }
  /// What to show when the person asked for something that needs the server (sign in, refresh): offline says so plainly.
  public var actionMessage: String {
    isOffline || isUnreachable ? "You're offline." : message
  }
}
