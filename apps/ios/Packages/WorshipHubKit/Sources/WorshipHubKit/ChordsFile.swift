import Foundation
import CoreFoundation
/// What a chords file gave: chords on the timeline (whole milliseconds, names spelled for the song's key), and what was left out.
public struct ChordsFileResult: Sendable, Equatable {
  public struct Chord: Sendable, Equatable {
    public let start: Int
    public let end: Int
    /// the chord at the three detail levels (root and quality); "N" at all three for no chord
    public let basic: String
    public let simple: String
    public let complex: String
  }
  public let chords: [Chord]
  /// the key's name as the key file gave it, else the song's own key, else ""
  public let key: String
  /// chords that start after the end of the song, left out
  public let trimmed: Int
  /// "42 chords · key G"
  public var summary: String {
    let count = chords.filter { $0.simple != "N" }.count
    return "\(count) chord\(count == 1 ? "" : "s")" + (key.isEmpty ? "" : " · key \(key)")
  }
}
public enum ChordsFileError: Error, LocalizedError, Equatable {
  case tooBig, notAChordsFile, noChords, badRow, badQualities, tooMany
  public var errorDescription: String? {
    switch self {
    case .tooBig: "That file is too big to be a chords file. Try another file."
    case .notAChordsFile: "That isn't a chords file this app can read. Try another file."
    case .noChords: "That chords file has no usable chords. Try another file."
    case .badRow: "That chords file has a mistake in it, so none of it was used. Try another file."
    case .badQualities: "That chords file's list of chord types can't be read. Try another file."
    case .tooMany: "That chords file has too many chords. Try another file."
    }
  }
}
/// The chords JSON (the one format read so far): `qualities` (names) and `chords`, rows of
/// `[start seconds, end seconds, root 0-11 or -1 for no chord, quality index, confidence?]`, in time order. Other keys are ignored.
///
/// Rules (the same on both apps, see docs/native-apps.md):
/// - Any row that has fewer than 4 values, a start or end that is not a finite non-negative number, a start that is not after the
///   one before it or an end that is not after its own start (in whole milliseconds), a root outside -1...11, or (with a root) a
///   quality index outside the list, refuses the whole file. Nothing is dropped silently.
/// - Chords that start after the song's length are trimmed, the one exception.
/// - Spelling: the key file's key (`summary.key.pitchClass`, `mode`) decides sharps or flats, else the song's own key, else sharps.
///   Flats are used for F, Bb, Eb, Ab, Db and Gb major and their relative minors.
/// - Names: root, then the quality's full name (simple and complex) or its triad (basic); an unknown quality name is the bare root.
public enum ChordsFile {
  public static let maxBytes = BeatFile.maxBytes
  public static let maxChords = 20_000
  static let maxQualities = 64
  /// full name, then the triad (basic)
  static let qualityNames: [String: (String, String)] = [
    "maj": ("", ""), "min": ("m", "m"), "dim": ("dim", "dim"), "aug": ("aug", "aug"), "maj6": ("6", ""), "min6": ("m6", "m"),
    "7": ("7", ""), "maj7": ("maj7", ""), "min7": ("m7", "m"), "minmaj7": ("m(maj7)", "m"), "dim7": ("dim7", "dim"),
    "hdim7": ("m7b5", "dim"), "sus2": ("sus2", "sus2"), "sus4": ("sus4", "sus4"),
  ]
  static let sharps = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]
  static let flats = ["C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B"]
  /// Whether a key is written with flats: F major and the flat keys, and their relative minors.
  static func flatKey(pitchClass: Int, minor: Bool) -> Bool {
    [5, 10, 3, 8, 1, 6].contains(minor ? (pitchClass + 3) % 12 : pitchClass)
  }
  /// What a key file says: its name and where it sits (nil when the data is not a key file or its key can't be used).
  public struct KeyInfo: Sendable, Equatable {
    public let name: String
    public let pitchClass: Int
    public let minor: Bool
  }
  public static func keyInfo(_ data: Data) -> KeyInfo? {
    guard data.count <= maxBytes, let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
      let key = (root["summary"] as? [String: Any])?["key"] as? [String: Any],
      let pc = number(key["pitchClass"]), pc == pc.rounded(), (0...11).contains(pc), let mode = key["mode"] as? String
    else { return nil }
    return KeyInfo(name: (key["name"] as? String).map { String($0.prefix(24)) } ?? "", pitchClass: Int(pc), minor: mode == "minor")
  }
  /// A key as the song has it typed ("G", "Ebm", "D minor"): its tonic and mode; nil when it is not a key.
  static func parseKey(_ raw: String) -> (pitchClass: Int, minor: Bool)? {
    let text = raw.replacingOccurrences(of: "♯", with: "#").replacingOccurrences(of: "♭", with: "b")
    guard let m = text.wholeMatch(of: /\s*([A-Ga-g])([#b]?)\s*([mM](?:[iI][nN](?:[oO][rR])?)?|[mM][aA][jJ](?:[oO][rR])?)?\s*/) else { return nil }
    let base = ["C": 0, "D": 2, "E": 4, "F": 5, "G": 7, "A": 9, "B": 11][String(m.1).uppercased()]!
    let shift = m.2 == "#" ? 1 : m.2 == "b" ? -1 : 0
    let mode = m.3.map { String($0).lowercased() } ?? ""
    return ((base + shift + 12) % 12, mode.hasPrefix("m") && !mode.hasPrefix("maj"))
  }
  /// Whether `data` is a chords file by its content (an object with a `chords` list).
  public static func recognises(_ data: Data) -> Bool {
    guard data.count <= maxBytes, let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return false }
    return root["chords"] is [Any]
  }
  public static func read(_ data: Data, keyFile: Data? = nil, songKey: String? = nil, duration: Double? = nil) throws -> ChordsFileResult {
    guard data.count <= maxBytes else { throw ChordsFileError.tooBig }
    guard let object = try? JSONSerialization.jsonObject(with: data), let root = object as? [String: Any], let rows = root["chords"] as? [Any] else {
      throw ChordsFileError.notAChordsFile
    }
    if let version = root["schemaVersion"], number(version) != 1 { throw ChordsFileError.notAChordsFile }
    guard rows.count <= maxChords else { throw ChordsFileError.tooMany }
    var qualities: [String] = []
    if let raw = root["qualities"] {
      guard let list = raw as? [Any], list.count <= maxQualities else { throw ChordsFileError.badQualities }
      for item in list {
        guard let name = item as? String else { throw ChordsFileError.badQualities }
        qualities.append(name)
      }
    }
    var cap: Double?
    if let duration, duration.isFinite, duration > 0 { cap = duration }
    else if let audio = root["audio"] as? [String: Any], let seconds = number(audio["durationSeconds"]), seconds > 0 { cap = seconds }
    // the key: its file, else the song's own, else sharps
    let info = keyFile.flatMap(keyInfo)
    let typed = songKey.flatMap(parseKey)
    let usesFlats: Bool
    if let info { usesFlats = flatKey(pitchClass: info.pitchClass, minor: info.minor) }
    else if let typed { usesFlats = flatKey(pitchClass: typed.pitchClass, minor: typed.minor) }
    else { usesFlats = false }
    let names = usesFlats ? flats : sharps
    var chords: [ChordsFileResult.Chord] = []
    var lastStart = -1
    for row in rows {
      guard let cells = row as? [Any], cells.count >= 4, let start = number(cells[0]), let end = number(cells[1]), start >= 0, end >= 0, start < 1e9, end < 1e9,
        let rootValue = number(cells[2]), rootValue == rootValue.rounded(), (-1...11).contains(rootValue), let index = number(cells[3]), index == index.rounded()
      else { throw ChordsFileError.badRow }
      let s = Beats.milliseconds(start), e = Beats.milliseconds(end)
      guard s > lastStart, e > s else { throw ChordsFileError.badRow }
      lastStart = s
      let root = Int(rootValue)
      if root < 0 {
        chords.append(.init(start: s, end: e, basic: "N", simple: "N", complex: "N"))
        continue
      }
      guard index >= 0, index < Double(qualities.count) else { throw ChordsFileError.badRow }
      let (full, basic) = qualityNames[qualities[Int(index)]] ?? ("", "")
      chords.append(.init(start: s, end: e, basic: names[root] + basic, simple: names[root] + full, complex: names[root] + full))
    }
    guard !rows.isEmpty else { throw ChordsFileError.noChords }
    var late = 0
    if let cap {
      let keep = chords.prefix { Double($0.start) / 1000 <= cap }.count
      late = chords.count - keep
      chords = Array(chords.prefix(keep))
    }
    guard chords.contains(where: { $0.simple != "N" }) else { throw ChordsFileError.noChords }
    let keyName = info?.name ?? (typed == nil ? "" : songKey?.trimmingCharacters(in: .whitespaces) ?? "")
    return ChordsFileResult(chords: chords, key: keyName, trimmed: late)
  }
  private static func number(_ value: Any?) -> Double? {
    guard let n = value as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID() else { return nil }
    let d = n.doubleValue
    return d.isFinite ? d : nil
  }
}
/// The analysis a device song keeps beside song.json (`analysis.json`): the stored shape church songs have (`v`, `key`, `bpm`, `beats` as
/// [ms, beat in the bar], `chords` as [start ms, end ms, basic, simple, complex, bass], empty `sections` and `lines`), so the chart and the
/// Chords view read it as they read a church song's.
public enum DeviceAnalysis {
  public static let fileName = "analysis.json"
  public static func data(chords: ChordsFileResult, beats: BeatSet?) -> Data {
    let object: [String: Any] = [
      "v": 1,
      "key": chords.key,
      "bpm": beats?.bpm ?? 0,
      "beats": beats.map { set in zip(set.beats, set.barCounts).map { [$0, $1] } } ?? [],
      "chords": chords.chords.map { [$0.start, $0.end, $0.basic, $0.simple, $0.complex, ""] as [Any] },
      "sections": [] as [Any],
      "lines": [] as [Any],
    ]
    return (try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys])) ?? Data()
  }
  /// A stored analysis with the song's beats as they are now (the beats can change after the chords were added).
  static func withBeats(_ stored: Data, _ beats: BeatSet?) -> Data {
    guard var object = (try? JSONSerialization.jsonObject(with: stored)) as? [String: Any] else { return stored }
    object["bpm"] = beats?.bpm ?? 0
    object["beats"] = beats.map { set in zip(set.beats, set.barCounts).map { [$0, $1] } } ?? []
    return (try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys])) ?? stored
  }
}
extension BeatSet {
  /// The beat in the bar of every beat (1 starts a bar); beats before the first bar start are the last beats of the bar before it.
  public var barCounts: [Int] {
    let bars = Set(downbeats)
    guard let first = downbeats.min(), meter > 0 else { return beats.map { _ in 1 } }
    var n = 0
    return beats.indices.map { i in
      if i < first { return (meter - first % meter + i) % meter + 1 }
      n = bars.contains(i) ? 1 : n + 1
      return n
    }
  }
}
