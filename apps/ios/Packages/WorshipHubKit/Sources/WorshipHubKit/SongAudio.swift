import Foundation
import OpenAPIRuntime
import WorshipHubAPI

/// One stem of a song, as its manifest lists it, in the order a band reads a mix.
public struct SongStem: Sendable, Hashable, Identifiable {
  /// the manifest's `file` (unique within the song)
  public let id: String
  public let name: String
  public let group: String
  /// the combined stem of its group
  public let mix: Bool
  /// where to download it, with its fingerprint when the manifest has one
  public let url: URL
  /// the fingerprint of the file's content (`?v=`): with it a saved copy can never be out of date
  public let version: String?
}

/// A download quality of a song: standard, saver, original. `bytes`: all its stems together, when known.
public struct StemTier: Sendable, Hashable {
  public let id: String
  public let bytes: Int64?
}

/// What the player needs of a song's audio: its stems, the quality they come in, and the beats for the click.
public struct SongAudio: Sendable {
  public let songId: String
  /// the download quality (standard, saver, original), nil for a song published with one quality only
  public let tier: String?
  /// every quality the song has
  public let tiers: [StemTier]
  public let stems: [SongStem]
  public let key: String?
  public let bpm: Double?
  public let meter: Int?
  /// seconds of every beat, and whether it starts a bar
  public let beats: [(time: Double, downbeat: Bool)]

  /// About how many bytes this quality's stems are (all of them), when the manifest says.
  public var bytes: Int64? { tiers.first { $0.id == tier }?.bytes }

  /// The quality to use: `wanted`, else "standard", else the first the song has.
  public static func pick(_ wanted: String, from tiers: [String]) -> String? {
    tiers.isEmpty ? nil : (tiers.first { $0 == wanted } ?? tiers.first { $0 == "standard" } ?? tiers[0])
  }

  /// Reads a stems manifest (the file's bytes) into what the player needs, in quality `tier`.
  public static func read(manifest data: Data, songId: String, baseURL: URL, quality: String) throws -> SongAudio {
    try WorshipHub.refuseDeviceSong(songId)
    let manifest = try JSONDecoder().decode(Components.Schemas.StemManifest.self, from: data)
    let tiers = (manifest.tiers ?? []).filter { !$0.id.isEmpty }.map { StemTier(id: $0.id, bytes: $0.bytes.map { Int64($0) }) }
    let tier = pick(quality, from: tiers.map(\.id))
    let folder = baseURL.appendingPathComponent("api/songs/\(songId)/stems/")
    let stems = manifest.stems.compactMap { stem -> SongStem? in
      // a tier's files are at <tier>/<file> next to the manifest; "original" sits beside it. `file` may be URL-encoded
      let relative = tier.map { $0 == "original" ? stem.file : "\($0)/\(stem.file)" } ?? stem.file
      guard var parts = URLComponents(url: URL(string: relative, relativeTo: folder) ?? folder, resolvingAgainstBaseURL: true) else { return nil }
      let version = tier.flatMap { stem.v?.additionalProperties[$0] }.flatMap { $0.range(of: #"^[0-9a-f]{8,64}$"#, options: .regularExpression) != nil ? $0 : nil }
      if let version { parts.queryItems = [URLQueryItem(name: "v", value: version)] }
      guard let url = parts.url else { return nil }
      let fileName = (stem.file.removingPercentEncoding ?? stem.file).split(separator: "/").last.map(String.init) ?? stem.file
      return SongStem(id: stem.file, name: stem.name ?? WorshipHub.prettyName(fileName), group: stem.group ?? "", mix: stem.mix == true, url: url, version: version)
    }
    let music = manifest.music
    let beatTimes = (music?.beats ?? []).map { $0 / 1000 }
    let downbeats = Set((music?.downbeats ?? []).compactMap { Int(exactly: $0) })
    return SongAudio(
      songId: songId,
      tier: tier,
      tiers: tiers,
      stems: stems.sorted(by: WorshipHub.bandOrder),
      key: music?.key,
      bpm: music?.bpm,
      meter: music?.meter.map { Int($0) },
      beats: beatTimes.enumerated().map { ($0.element, downbeats.contains($0.offset)) }
    )
  }
}

extension WorshipHub {
  /// The song's stems manifest, read into what the player needs. `quality` is the one wanted; "standard" when the song does
  /// not have it, else the first it has.
  public func songAudio(_ songId: String, quality: String = "standard") async throws -> SongAudio {
    switch try await songFile(songId, "stems/manifest.json") {
    case .fresh(let data, _): return try SongAudio.read(manifest: data, songId: songId, baseURL: baseURL, quality: quality)
    case .missing: throw APIError.refused("This song has no stems yet.")
    case .notModified: throw APIError.unexpected(status: 304)
    }
  }

  /// "lead_vocals.mp3" -> "lead vocals"
  static func prettyName(_ file: String) -> String {
    file.replacingOccurrences(of: #"\.(mp3|wav|m4a|aac|ogg|flac)$"#, with: "", options: [.regularExpression, .caseInsensitive])
      .replacingOccurrences(of: "_+", with: " ", options: .regularExpression)
      .trimmingCharacters(in: .whitespaces)
  }

  /// The order a band reads a mix in (as on the web): click, vocals, drums, bass, guitars, keys, anything else, "other" last.
  /// By the top-level folder when there is one, else the stem's name; a group's combined stem comes before its parts.
  static func bandOrder(_ a: SongStem, _ b: SongStem) -> Bool {
    let unit = { (s: SongStem) in s.group.isEmpty ? s.name : String(s.group.components(separatedBy: " / ")[0]) }
    let rank = { (u: String) -> Int in
      let rules: [(String, Int)] = [("^(metronome|click)", 0), ("vocal|vox", 1), ("drum|perc|kick|snare|tom|cymbal|hat", 2), ("bass", 3), ("guitar|gtr", 4), ("piano|keys|keyboard", 5), ("^other", 9)]
      return rules.first { u.lowercased().range(of: $0.0, options: .regularExpression) != nil }?.1 ?? 6
    }
    let (ua, ub) = (unit(a), unit(b))
    if rank(ua) != rank(ub) { return rank(ua) < rank(ub) }
    let byUnit = ua.compare(ub, options: .numeric)
    if byUnit != .orderedSame { return byUnit == .orderedAscending }
    if a.group != b.group { return a.group < b.group }
    if a.mix != b.mix { return a.mix }
    return a.name.compare(b.name, options: .numeric) == .orderedAscending
  }

  /// A request for a song file, signed in (the session token).
  public func fileRequest(_ url: URL) -> URLRequest {
    var request = URLRequest(url: url)
    if let token = tokens.read() { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
    return request
  }

  /// The song's chart (ChordPro text), or nil when it has none.
  public func chart(_ songId: String) async throws -> String? {
    switch try await songFile(songId, "chart.pro") {
    case .fresh(let data, _):
      let text = String(decoding: data, as: UTF8.self)
      return text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : text
    case .missing: return nil
    case .notModified: return nil
    }
  }
}

/// A song's stems on the device, for the storage screen.
public struct SongStorage: Sendable, Identifiable {
  public var id: String { songId }
  public let songId: String
  public let bytes: Int64
  public let files: Int
  /// the qualities on the device
  public let tiers: [String]
  public let lastUsed: Date?
  /// when its newest file arrived
  public let downloaded: Date?
}

/// Song stems on the device, in the app's caches (the system may clear them when the phone runs out of space): one folder per
/// song and quality, a file per stem and fingerprint, so a changed stem is downloaded again. It remembers when each song was
/// last played, and tidies up: songs not played for `idleDays` go, then the least played while over `limit` bytes. Songs in
/// `keep` (the next service's, those kept on purpose) stay.
public actor StemFiles {
  // church downloads only (songs on this device never count): 5 GB, John (Jan 2027)
  public static let limit: Int64 = 5_000_000_000
  public static let idleDays = 5.0

  private let root: URL
  private let api: WorshipHub
  private let session: URLSession
  private var used: [String: Date]
  private var indexURL: URL { root.appendingPathComponent("used.json") }

  public init(api: WorshipHub, root: URL? = nil, session: URLSession = WorshipHub.session) {
    self.api = api
    self.session = session
    let root = root ?? FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("stems", isDirectory: true)
    self.root = root
    used = (try? Data(contentsOf: root.appendingPathComponent("used.json"))).flatMap { try? JSONDecoder().decode([String: Date].self, from: $0) } ?? [:]
  }

  /// Where a stem is kept on the device (whether or not it is there yet).
  public func place(of stem: SongStem, in audio: SongAudio) -> URL {
    let safe = stem.id.replacingOccurrences(of: "/", with: "__")
    return root.appendingPathComponent(audio.songId, isDirectory: true)
      .appendingPathComponent(audio.tier ?? "single", isDirectory: true)
      .appendingPathComponent(stem.version.map { "\($0)-\(safe)" } ?? safe)
  }

  public func saved(_ stem: SongStem, in audio: SongAudio) -> URL? {
    // a song of this device's library: its stems are files here already, never downloaded
    if stem.url.isFileURL { return FileManager.default.fileExists(atPath: stem.url.path) ? stem.url : nil }
    let url = place(of: stem, in: audio)
    return FileManager.default.fileExists(atPath: url.path) ? url : nil
  }

  /// Whether every one of `stems` is on the device in this quality.
  public func has(_ stems: [SongStem], in audio: SongAudio) -> Bool {
    stems.allSatisfy { saved($0, in: audio) != nil }
  }

  /// The same stem (its name starts with the content's fingerprint) under another song, if one is on the device.
  private func twin(of target: URL) -> URL? {
    let fm = FileManager.default
    let tier = target.deletingLastPathComponent().lastPathComponent
    let own = target.deletingLastPathComponent().deletingLastPathComponent().lastPathComponent
    for folder in (try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? [] where folder.hasDirectoryPath && folder.lastPathComponent != own {
      let candidate = folder.appendingPathComponent(tier, isDirectory: true).appendingPathComponent(target.lastPathComponent)
      if fm.fileExists(atPath: candidate.path) { return candidate }
    }
    return nil
  }
  /// Makes `target` a hard link to the same stem under another song, when there is one: both songs keep their own folder, the bytes
  /// are on the phone once, and removing one song never takes the file from the other. False: nothing to link (or no link possible).
  @discardableResult
  func linkTwin(at target: URL) -> Bool {
    guard let other = twin(of: target) else { return false }
    let fm = FileManager.default
    try? fm.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
    return (try? fm.linkItem(at: other, to: target)) != nil
  }
  /// Which file on the disk this is (two hard links of one file have the same identity).
  private func identity(_ url: URL) -> String? {
    guard let attributes = try? FileManager.default.attributesOfItem(atPath: url.path),
      let number = (attributes[.systemFileNumber] as? NSNumber)?.stringValue
    else { return nil }
    return "\((attributes[.systemNumber] as? NSNumber)?.stringValue ?? "")-\(number)"
  }
  /// Every stem file under the root: its song, quality and path.
  private func allFiles() -> [(song: String, tier: String, url: URL)] {
    let fm = FileManager.default
    var found: [(String, String, URL)] = []
    for song in ((try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []).filter(\.hasDirectoryPath) {
      for tier in ((try? fm.contentsOfDirectory(at: song, includingPropertiesForKeys: nil)) ?? []).filter(\.hasDirectoryPath) {
        for file in (try? fm.contentsOfDirectory(at: tier, includingPropertiesForKeys: nil)) ?? [] {
          found.append((song.lastPathComponent, tier.lastPathComponent, file))
        }
      }
    }
    return found
  }
  /// Stems that are on the phone twice (the same song in two churches, saved before they were linked) become one file again. Only
  /// files of the same quality and name, the same size and the same bytes are joined. Returns the bytes given back.
  @discardableResult
  public func dedupe() -> Int64 {
    let fm = FileManager.default
    var first: [String: URL] = [:]
    var freed: Int64 = 0
    for item in allFiles().sorted(by: { $0.url.path < $1.url.path }) where !item.url.lastPathComponent.hasSuffix(".part") {
      let key = "\(item.tier)/\(item.url.lastPathComponent)"
      guard let kept = first[key] else {
        first[key] = item.url
        continue
      }
      let a = identity(kept)
      let b = identity(item.url)
      if a != nil, a == b { continue }
      let size = ((try? fm.attributesOfItem(atPath: item.url.path))?[.size] as? NSNumber)?.int64Value ?? -1
      let keptSize = ((try? fm.attributesOfItem(atPath: kept.path))?[.size] as? NSNumber)?.int64Value ?? -2
      guard size == keptSize, fm.contentsEqual(atPath: kept.path, andPath: item.url.path) else { continue }
      // link beside it first, then swap, so a failure never leaves the song without its file
      let swap = item.url.appendingPathExtension("link")
      try? fm.removeItem(at: swap)
      guard (try? fm.linkItem(at: kept, to: swap)) != nil else { continue }
      if (try? fm.removeItem(at: item.url)) != nil, (try? fm.moveItem(at: swap, to: item.url)) != nil {
        freed += size
      } else {
        try? fm.removeItem(at: swap)
      }
    }
    return freed
  }
  /// The stem on the device, downloaded first when it is not there. `urgent`: needed to play now (else it waits behind them).
  public func file(for stem: SongStem, in audio: SongAudio, urgent: Bool = true) async throws -> URL {
    if let url = saved(stem, in: audio) { return url }
    try WorshipHub.refuseDeviceSong(audio.songId)
    guard !stem.url.isFileURL else { throw APIError.refused("This song's file is missing from this device.") }
    // the same stem is here already under another song (a song two churches share): one file on the phone, linked, nothing downloaded
    if stem.version != nil, !stem.url.isFileURL, linkTwin(at: place(of: stem, in: audio)) { return place(of: stem, in: audio) }
    try await api.ensureChurch(reportRemoval: true)
    var request = await api.fileRequest(stem.url)
    request.networkServiceType = urgent ? .responsiveData : .background
    let session = session
    let (temporary, response): (URL, URLResponse) = try await withCheckedThrowingContinuation { done in
      let task = session.downloadTask(with: request) { url, response, error in
        if let error { return done.resume(throwing: error) }
        guard let url, let response else { return done.resume(throwing: URLError(.badServerResponse)) }
        // the file is removed when this returns: keep it
        let kept = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        do {
          try FileManager.default.moveItem(at: url, to: kept)
          done.resume(returning: (kept, response))
        } catch {
          done.resume(throwing: error)
        }
      }
      task.priority = urgent ? URLSessionTask.highPriority : URLSessionTask.lowPriority
      task.resume()
    }
    let status = (response as? HTTPURLResponse)?.statusCode ?? 0
    guard status == 200 else {
      try? FileManager.default.removeItem(at: temporary)
      // only the API's own 401 ends the session
      if status == 401 {
        if let http = response as? HTTPURLResponse, SessionVerdict.isJSON(http) { throw api.signedOut() }
        throw APIError.unavailable
      }
      throw APIError.unexpected(status: status)
    }
    let url = place(of: stem, in: audio)
    try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
    try? FileManager.default.removeItem(at: url)
    try FileManager.default.moveItem(at: temporary, to: url)
    return url
  }

  /// The song was played (or opened) now: it is the last to go.
  public func touch(_ songId: String, at date: Date = Date()) {
    guard !DeviceID.looksLikeDevice(songId) else { return }
    used[songId] = date
    writeIndex()
  }

  private func writeIndex() {
    try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    try? JSONEncoder().encode(used).write(to: indexURL, options: .atomic)
  }

  /// What each song has on the device, most recently played first.
  public func report() -> [SongStorage] {
    let fm = FileManager.default
    let songs = (try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil).filter(\.hasDirectoryPath)) ?? []
    return songs.map { folder in
      var bytes: Int64 = 0
      var files = 0
      var newest: Date?
      var tiers: [String] = []
      for tier in (try? fm.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? [] where tier.hasDirectoryPath {
        tiers.append(tier.lastPathComponent)
        for file in (try? fm.contentsOfDirectory(at: tier, includingPropertiesForKeys: [.fileSizeKey, .contentModificationDateKey])) ?? [] {
          let values = try? file.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
          bytes += Int64(values?.fileSize ?? 0)
          files += 1
          if let date = values?.contentModificationDate, date > (newest ?? .distantPast) { newest = date }
        }
      }
      let id = folder.lastPathComponent
      return SongStorage(songId: id, bytes: bytes, files: files, tiers: tiers.sorted(), lastUsed: used[id], downloaded: newest)
    }
    .sorted { ($0.lastUsed ?? .distantPast) > ($1.lastUsed ?? .distantPast) }
  }

  /// All songs' stems together, in bytes: a stem two songs share counts once.
  public func total() -> Int64 {
    var seen = Set<String>()
    var bytes: Int64 = 0
    for item in allFiles() where !item.url.lastPathComponent.hasSuffix(".part") {
      if let id = identity(item.url), !seen.insert(id).inserted { continue }
      bytes += ((try? FileManager.default.attributesOfItem(atPath: item.url.path))?[.size] as? NSNumber)?.int64Value ?? 0
    }
    return bytes
  }

  /// Removes songs not played for `idleDays`, then the least recently played while the total is over `limit`. Never one in
  /// `keep`. Returns the songs removed.
  @discardableResult
  public func tidy(keep: Set<String>, now: Date = Date(), limit: Int64 = StemFiles.limit, idleDays: Double = StemFiles.idleDays) -> [String] {
    var songs = report()
    var removed: [String] = []
    for song in songs where !keep.contains(song.songId) {
      // a song never played here (downloaded for a service, say) counts from when it arrived
      let last = song.lastUsed ?? song.downloaded ?? now
      if now.timeIntervalSince(last) > idleDays * 86_400 {
        remove(song.songId)
        removed.append(song.songId)
      }
    }
    songs.removeAll { removed.contains($0.songId) }
    // a stem two songs share is on the phone once, so removing one of them may free nothing: look again after each
    for song in songs.reversed() where !keep.contains(song.songId) {
      if total() <= limit { break }
      remove(song.songId)
      removed.append(song.songId)
    }
    return removed
  }

  /// One song's stems, gone from the device.
  public func remove(_ songId: String) {
    guard !DeviceID.looksLikeDevice(songId) else { return }
    try? FileManager.default.removeItem(at: root.appendingPathComponent(songId, isDirectory: true))
    used[songId] = nil
    writeIndex()
  }

  /// Everything of every song, gone (sign-out).
  public func removeAll() {
    try? FileManager.default.removeItem(at: root)
    used = [:]
  }
}
