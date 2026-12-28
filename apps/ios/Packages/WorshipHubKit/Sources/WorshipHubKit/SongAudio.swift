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

/// What the player needs of a song's audio: its stems, the quality they come in, and the beats for the click.
public struct SongAudio: Sendable {
  public let songId: String
  /// the download quality (standard, saver, original), nil for a song published with one quality only
  public let tier: String?
  public let stems: [SongStem]
  public let key: String?
  public let bpm: Double?
  public let meter: Int?
  /// seconds of every beat, and whether it starts a bar
  public let beats: [(time: Double, downbeat: Bool)]
}

extension WorshipHub {
  /// The song's stems manifest, read into what the player needs. `quality` is the one wanted; "standard" when the song does
  /// not have it, else the first it has.
  public func songAudio(_ songId: String, quality: String = "standard") async throws -> SongAudio {
    let manifest: Components.Schemas.StemManifest
    switch try await client.getStemManifest(path: .init(songId: songId)) {
    case .ok(let r): manifest = try r.body.json
    case .unauthorized: throw signedOut()
    case .conflict: throw APIError.noActiveChurch
    case .notFound: throw APIError.refused("This song has no stems yet.")
    case .forbidden(let r): throw APIError.refused(try r.body.json.error)
    case .partialContent, .notModified, .rangeNotSatisfiable: throw APIError.unexpected(status: 206)
    case .undocumented(let status, _): throw APIError.unexpected(status: status)
    }
    let tiers = (manifest.tiers ?? []).map(\.id).filter { !$0.isEmpty }
    let tier = tiers.isEmpty ? nil : (tiers.first { $0 == quality } ?? tiers.first { $0 == "standard" } ?? tiers[0])
    let folder = baseURL.appendingPathComponent("api/songs/\(songId)/stems/")
    let stems = manifest.stems.compactMap { stem -> SongStem? in
      // a tier's files are at <tier>/<file> next to the manifest; "original" sits beside it. `file` may be URL-encoded
      let relative = tier.map { $0 == "original" ? stem.file : "\($0)/\(stem.file)" } ?? stem.file
      guard var parts = URLComponents(url: URL(string: relative, relativeTo: folder) ?? folder, resolvingAgainstBaseURL: true) else { return nil }
      let version = tier.flatMap { stem.v?.additionalProperties[$0] }.flatMap { $0.range(of: #"^[0-9a-f]{8,64}$"#, options: .regularExpression) != nil ? $0 : nil }
      if let version { parts.queryItems = [URLQueryItem(name: "v", value: version)] }
      guard let url = parts.url else { return nil }
      let fileName = (stem.file.removingPercentEncoding ?? stem.file).split(separator: "/").last.map(String.init) ?? stem.file
      return SongStem(id: stem.file, name: stem.name ?? Self.prettyName(fileName), group: stem.group ?? "", mix: stem.mix == true, url: url, version: version)
    }
    let music = manifest.music
    let beatTimes = (music?.beats ?? []).map { $0 / 1000 }
    let downbeats = Set((music?.downbeats ?? []).compactMap { Int(exactly: $0) })
    return SongAudio(
      songId: songId,
      tier: tier,
      stems: stems.sorted(by: Self.bandOrder),
      key: music?.key,
      bpm: music?.bpm,
      meter: music?.meter.map { Int($0) },
      beats: beatTimes.enumerated().map { ($0.element, downbeats.contains($0.offset)) }
    )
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
}

/// Song files on the device: stems are kept in the app's caches (the system may clear them when space runs out), one folder
/// per song and quality, a file per stem and fingerprint, so a changed stem is downloaded again.
public actor StemFiles {
  private let root: URL
  private let api: WorshipHub
  private let session: URLSession

  public init(api: WorshipHub, root: URL? = nil, session: URLSession = .shared) {
    self.api = api
    self.session = session
    self.root = root ?? FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("stems", isDirectory: true)
  }

  /// Where a stem is kept on the device (whether or not it is there yet).
  public func place(of stem: SongStem, in audio: SongAudio) -> URL {
    let safe = stem.id.replacingOccurrences(of: "/", with: "__")
    return root.appendingPathComponent(audio.songId, isDirectory: true)
      .appendingPathComponent(audio.tier ?? "single", isDirectory: true)
      .appendingPathComponent(stem.version.map { "\($0)-\(safe)" } ?? safe)
  }

  public func saved(_ stem: SongStem, in audio: SongAudio) -> URL? {
    let url = place(of: stem, in: audio)
    return FileManager.default.fileExists(atPath: url.path) ? url : nil
  }

  /// The stem on the device, downloaded first when it is not there.
  public func file(for stem: SongStem, in audio: SongAudio) async throws -> URL {
    if let url = saved(stem, in: audio) { return url }
    let (temporary, response) = try await session.download(for: api.fileRequest(stem.url))
    let status = (response as? HTTPURLResponse)?.statusCode ?? 0
    guard status == 200 else {
      try? FileManager.default.removeItem(at: temporary)
      throw status == 401 ? APIError.signedOut : APIError.unexpected(status: status)
    }
    let url = place(of: stem, in: audio)
    try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
    try? FileManager.default.removeItem(at: url)
    try FileManager.default.moveItem(at: temporary, to: url)
    return url
  }

  /// Everything of every song, gone (sign-out).
  public func removeAll() {
    try? FileManager.default.removeItem(at: root)
  }
}

extension WorshipHub {
  /// The song's chart (ChordPro text), or nil when it has none.
  public func chart(_ songId: String) async throws -> String? {
    switch try await client.getChart(path: .init(songId: songId)) {
    case .ok(let r):
      guard case .plainText(let body) = r.body else { return nil }
      let text = try await String(collecting: body, upTo: 1_000_000)
      return text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : text
    case .notFound: return nil
    case .unauthorized: throw signedOut()
    case .conflict: throw APIError.noActiveChurch
    case .forbidden(let r): throw APIError.refused(try r.body.json.error)
    case .partialContent, .notModified, .rangeNotSatisfiable: throw APIError.unexpected(status: 206)
    case .undocumented(let status, _): throw APIError.unexpected(status: status)
    }
  }
}
