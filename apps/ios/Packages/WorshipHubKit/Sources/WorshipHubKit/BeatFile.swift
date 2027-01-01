import Foundation
import CoreFoundation
/// What a beat file gave: the song's beats in the stored shape, and what was left out.
public struct BeatFileResult: Sendable, Equatable {
  public let set: BeatSet
  /// beats after the end of the song, left out (a file may run a little past the audio)
  public let trimmed: Int
  /// "130 bpm · 4/4 · 696 beats"
  public var summary: String { "\(Beats.describe(bpm: set.bpm, meter: set.meter)) · \(set.beats.count) beat\(set.beats.count == 1 ? "" : "s")" }
}
/// Why a beat file was refused, in words a person can be shown.
public enum BeatFileError: Error, LocalizedError, Equatable {
  case tooBig, notABeatFile, noBeats, badMeter, badTempo, tooMany, badRow
  public var errorDescription: String? {
    switch self {
    case .tooBig: "That file is too big to be a beat file. Try another file."
    case .notABeatFile: "That isn't a beat file this app can read. Try another file."
    case .noBeats: "That beat file has no usable beats. Try another file."
    case .badMeter: "That beat file has a number of beats per bar this app can't use. Try another file."
    case .badTempo: "That beat file has a tempo this app can't use. Try another file."
    case .tooMany: "That beat file has too many beats. Try another file."
    case .badRow: "That beat file has a mistake in it, so none of it was used. Try another file."
    }
  }
}
/// One kind of beat file. Adding a format means adding a type here and listing it in `BeatFile.formats`.
public protocol BeatFileFormat: Sendable {
  /// The beats of a file in this format; nil when the file is not in this format (another one may read it). `duration` is the
  /// song's length in seconds when it is known: beats after it are left out.
  static func read(_ data: Data, duration: Double?, useFileDuration: Bool) throws -> BeatFileResult?
}
/// The one place that reads beat files from outside (a picked file, or one inside an imported folder or zip). Input is untrusted:
/// it is size-capped and never crashes, whatever it holds.
public enum BeatFile {
  /// bytes a beat file may have (20,000 rows are about 0.6 MB)
  public static let maxBytes = 2 * 1024 * 1024
  /// the formats read so far, tried in order
  public static let formats: [any BeatFileFormat.Type] = [BeatGridJSON.self]
  /// Extensions taken automatically from a folder or zip, and offered by the picker.
  public static let extensions: Set<String> = ["json"]
  public static func isCandidate(_ name: String) -> Bool { extensions.contains((name as NSString).pathExtension.lowercased()) }
  /// File names tried first in a folder or zip (lower case); any other .json there is tried after them.
  static let preferredNames = ["beat_grid.json", "beats.json", "beat.json"]
  /// `useFileDuration` false (a scan, before the song's real length is known) trims nothing by the file's own `audio.durationSeconds`.
  public static func read(_ data: Data, duration: Double? = nil, useFileDuration: Bool = true) throws -> BeatFileResult {
    guard data.count <= maxBytes else { throw BeatFileError.tooBig }
    for format in formats {
      if let result = try format.read(data, duration: duration, useFileDuration: useFileDuration) { return result }
    }
    throw BeatFileError.notABeatFile
  }
}
/// The beat-grid JSON (the one format read so far): `schemaVersion` 1, `audio.durationSeconds`, `summary.displayBpm`,
/// `summary.meter.numerator` and `beats`, rows of `[seconds, downbeat (1 or 0), confidence?]` in time order. Other keys are ignored.
///
/// Rules (the same on both apps, see docs/native-apps.md):
/// - Any row that is not a finite non-negative time with a 0 or 1 flag, or whose time (in whole milliseconds) is not after the
///   one before it, refuses the whole file. Nothing is dropped silently.
/// - Beats after the song's length are trimmed, the one exception (the song's own length when known, else `audio.durationSeconds`).
/// - Rows before the first downbeat are a pickup: counted as the last beats of the bar before it. A file with no downbeat at all
///   starts a bar on its first beat and every `meter` beats after it.
/// - The time signature is `summary.meter.numerator` (1 to 16, 4 when missing; anything else refuses the file); the tempo is
///   `summary.displayBpm` (30 to 300; anything else refuses the file), or the median gap of the beats when it is missing.
/// - At least 2 usable beats and at most 20,000 rows.
public enum BeatGridJSON: BeatFileFormat {
  public static func read(_ data: Data, duration: Double?, useFileDuration: Bool = true) throws -> BeatFileResult? {
    guard let object = try? JSONSerialization.jsonObject(with: data), let root = object as? [String: Any], let rows = root["beats"] as? [Any] else { return nil }
    if let version = root["schemaVersion"], number(version) != 1 { return nil }
    guard rows.count <= Beats.maxBeats else { throw BeatFileError.tooMany }
    // the song's own length wins; else the file's
    var cap: Double?
    if let duration, duration.isFinite, duration > 0 { cap = duration }
    else if useFileDuration, let audio = root["audio"] as? [String: Any], let seconds = number(audio["durationSeconds"]), seconds > 0 { cap = seconds }
    var times: [Int] = []
    var flags: [Bool] = []
    for row in rows {
      guard let cells = row as? [Any], cells.count >= 2, let t = number(cells[0]), t >= 0, t < 1e9, let flag = number(cells[1]), flag == 0 || flag == 1 else { throw BeatFileError.badRow }
      let ms = Beats.milliseconds(t)
      if let last = times.last, ms <= last { throw BeatFileError.badRow }
      times.append(ms)
      flags.append(flag == 1)
    }
    guard !rows.isEmpty else { throw BeatFileError.noBeats }
    // every row is checked first; only then are the beats after the song's end trimmed
    var late = 0
    if let cap {
      let keep = times.prefix { Double($0) / 1000 <= cap }.count
      late = times.count - keep
      times = Array(times.prefix(keep))
      flags = Array(flags.prefix(keep))
    }
    guard times.count >= 2 else { throw BeatFileError.noBeats }
    var summary: [String: Any]?
    if let raw = root["summary"] {
      guard let object = raw as? [String: Any] else { throw BeatFileError.badMeter }
      summary = object
    }
    var meter = 4
    if let rawMeter = summary?["meter"] {
      guard let meterObject = rawMeter as? [String: Any] else { throw BeatFileError.badMeter }
      if let raw = meterObject["numerator"] {
        guard let n = number(raw), n == n.rounded(), let value = Int(exactly: n), Beats.meterRange.contains(value) else { throw BeatFileError.badMeter }
        meter = value
      }
    }
    var bpm: Double?
    if let raw = summary?["displayBpm"] {
      guard let value = number(raw), Beats.bpmRange.contains(value) else { throw BeatFileError.badTempo }
      bpm = value
    } else {
      let gaps = zip(times.dropFirst(), times).map { Double($0 - $1) }.sorted()
      let median = gaps.count % 2 == 1 ? gaps[gaps.count / 2] : (gaps[gaps.count / 2 - 1] + gaps[gaps.count / 2]) / 2
      bpm = 60_000 / median
    }
    guard let tempo = bpm, Beats.bpmRange.contains(tempo) else { throw BeatFileError.badTempo }
    // counting, as the server's reader does: beats before the first downbeat are the last beats of the bar before it
    var downbeats: [Int] = []
    if let first = flags.firstIndex(of: true) {
      for i in times.indices {
        if i < first {
          if (meter - first % meter + i) % meter == 0 { downbeats.append(i) }
        } else if flags[i] {
          downbeats.append(i)
        }
      }
    } else {
      downbeats = Array(stride(from: 0, to: times.count, by: meter))
    }
    let set = BeatSet(bpm: (tempo * 100).rounded() / 100, meter: meter, beats: times, downbeats: downbeats)
    return BeatFileResult(set: set, trimmed: late)
  }
  /// A JSON number as a finite Double; not a boolean, string or null.
  private static func number(_ value: Any?) -> Double? {
    guard let n = value as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID() else { return nil }
    let d = n.doubleValue
    return d.isFinite ? d : nil
  }
}
