import Foundation

/// Chord names: transposing, and Nashville numbers counted from a key. The same rules as the web app
/// (apps/web/src/web/lib/chords.ts); contracts/golden/chords.json holds what the web answers, and the tests check this
/// against it.
///
///     Chords.transpose("E/G#", by: 2, flats: false) -> "F#/A#"
///     Chords.number("E/G#", in: Key("A")!)           -> "5/7"
public struct Key: Sendable, Hashable {
  /// 0 = C ... 11 = B
  public let tonic: Int
  public let minor: Bool

  public init(tonic: Int, minor: Bool) {
    self.tonic = Chords.mod12(tonic)
    self.minor = minor
  }

  /// "A", "Ab", "F#m", "Bm", "D major", "B minor"; nil when it is not a key.
  public init?(_ raw: String) {
    let text = raw.replacingOccurrences(of: "♯", with: "#").replacingOccurrences(of: "♭", with: "b")
    guard let m = text.wholeMatch(of: /\s*([A-Ga-g])([#b]?)\s*([mM](?:[iI][nN](?:[oO][rR])?)?|[mM][aA][jJ](?:[oO][rR])?)?\s*/) else { return nil }
    let mode = m.3.map { String($0).lowercased() } ?? ""
    self.init(tonic: Chords.pitch(String(m.1).uppercased(), String(m.2)), minor: mode.hasPrefix("m") && !mode.hasPrefix("maj"))
  }

  /// Whether the key is written with flats.
  public var flat: Bool {
    let mode = minor ? "m" : ""
    return Chords.flatKeys.contains(Chords.sharps[tonic] + mode) || Chords.flatKeys.contains(Chords.flats[tonic] + mode)
  }

  /// The key's usual name: "Ab", "F#m", "Bb".
  public var name: String { (flat ? Chords.flats : Chords.sharps)[tonic] + (minor ? "m" : "") }

  /// The key `semitones` up (or down).
  public func shifted(by semitones: Int) -> Key { Key(tonic: tonic + semitones, minor: minor) }

  /// The shortest move to `other`'s tonic, -5 to +6 semitones (the mode is ignored).
  public func semitones(to other: Key) -> Int {
    let up = Chords.mod12(other.tonic - tonic)
    return up > 6 ? up - 12 : up
  }
}

public enum Chords {
  static let sharps = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]
  static let flats = ["C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B"]
  static let letters: [String: Int] = ["C": 0, "D": 2, "E": 4, "F": 5, "G": 7, "A": 9, "B": 11]
  /// keys written with flats (major, and minor with an "m"); the rest use sharps
  static let flatKeys: Set<String> = ["F", "Bb", "Eb", "Ab", "Db", "Gb", "Dm", "Gm", "Cm", "Fm", "Bbm", "Ebm"]
  static let degrees = ["1", "b2", "2", "b3", "3", "4", "#4", "5", "b6", "6", "b7", "7"]
  static let steps: [String: Int] = ["1": 0, "2": 2, "3": 4, "4": 5, "5": 7, "6": 9, "7": 11]

  static func mod12(_ n: Int) -> Int { ((n % 12) + 12) % 12 }

  static func pitch(_ letter: String, _ accidental: String) -> Int {
    mod12((letters[letter] ?? 0) + (accidental == "#" ? 1 : accidental == "b" ? -1 : 0))
  }

  /// root letter and accidental, the rest of the name (quality, extensions), and a bass note after "/"
  private struct Parts {
    let letter: String, accidental: String, rest: String
    let bass: (letter: String, accidental: String)?
  }

  private static func parts(_ chord: String) -> Parts? {
    let text = chord.trimmingCharacters(in: .whitespacesAndNewlines)
    guard let m = text.wholeMatch(of: /([A-G])([#b]?)([^\/]*)(?:\/([A-G])([#b]?))?/) else { return nil }
    return Parts(letter: String(m.1), accidental: String(m.2), rest: String(m.3), bass: m.4.map { (String($0), String(m.5 ?? "")) })
  }

  /// Whether chords in `key` are spelled with flats (no key: keep what the chord used).
  public static func prefersFlats(_ key: Key?, chord: String = "") -> Bool {
    key.map(\.flat) ?? (chord.firstMatch(of: /^[A-G]b/) != nil)
  }

  /// Moves a chord by `semitones`. Text that is not a chord ("N.C.", "x2") stays as it is.
  public static func transpose(_ chord: String, by semitones: Int, flats: Bool) -> String {
    if semitones % 12 == 0 { return chord }
    guard let p = parts(chord) else { return chord }
    let names = flats ? Self.flats : sharps
    let root = names[mod12(pitch(p.letter, p.accidental) + semitones)]
    let bass = p.bass.map { "/" + names[mod12(pitch($0.letter, $0.accidental) + semitones)] } ?? ""
    return root + p.rest + bass
  }

  /// The same chord spelled with sharps or flats: "G#m7/D#" -> "Abm7/Eb".
  public static func respell(_ chord: String, flats: Bool) -> String {
    guard let p = parts(chord) else { return chord }
    let names = flats ? Self.flats : sharps
    // a natural note is spelled the same either way
    let name = { (letter: String, accidental: String) in accidental.isEmpty ? letter : names[pitch(letter, accidental)] }
    return name(p.letter, p.accidental) + p.rest + (p.bass.map { "/" + name($0.letter, $0.accidental) } ?? "")
  }

  /// A chord as a Nashville number in `key` (degrees of the major scale; a minor key counts from its relative major).
  public static func number(_ chord: String, in key: Key) -> String {
    guard let p = parts(chord) else { return chord }
    let one = key.minor ? mod12(key.tonic + 3) : key.tonic
    let degree = { (letter: String, accidental: String) in degrees[mod12(pitch(letter, accidental) - one)] }
    return degree(p.letter, p.accidental) + p.rest + (p.bass.map { "/" + degree($0.letter, $0.accidental) } ?? "")
  }

  /// A Nashville number back to a chord in `key`: "6m7" in A is F#m7, "5/7" is E/G#, "b7" in C is Bb. A flat degree is spelled
  /// with flats, a sharp one with sharps, else as the key is written. nil when the text is not a number.
  public static func chord(fromNumber text: String, in key: Key) -> String? {
    let cleaned = text.trimmingCharacters(in: .whitespacesAndNewlines).replacing("♭", with: "b", maxReplacements: 1).replacing("♯", with: "#", maxReplacements: 1)
    guard let m = cleaned.wholeMatch(of: /([b#]?)([1-7])([^\/]*)(?:\/([b#]?)([1-7]))?/) else { return nil }
    let one = key.minor ? mod12(key.tonic + 3) : key.tonic
    let note = { (accidental: String, digit: String) -> String in
      let pc = mod12(one + (steps[digit] ?? 0) + (accidental == "#" ? 1 : accidental == "b" ? -1 : 0))
      return (accidental == "b" ? flats : accidental == "#" ? sharps : key.flat ? flats : sharps)[pc]
    }
    let bass = m.5.map { "/" + note(String(m.4 ?? ""), String($0)) } ?? ""
    return note(String(m.1), String(m.2)) + String(m.3) + bass
  }

  /// How many semitones a service plays a song away from its recording: the shortest move between the two keys, nil
  /// when either is missing or not a key.
  public static func serviceShift(songKey: String?, serviceKey: String?) -> Int? {
    guard let songKey, let from = Key(songKey), let serviceKey, !serviceKey.trimmingCharacters(in: .whitespaces).isEmpty, let to = Key(serviceKey) else { return nil }
    return from.semitones(to: to)
  }
}

/// What a chart shows for its chords and key, given the key move, the capo and Numbers or Letters (as the web's chordDisplay).
public struct ChordDisplay: Sendable {
  public let original: Key?
  /// the key it sounds in
  public let sounding: Key?
  /// the shapes played, with the capo
  public let shapes: Key?
  let transpose: Int
  let capo: Int
  let numbers: Bool

  public init(chartKey: String, transpose: Int, capo: Int = 0, numbers: Bool) {
    original = Key(chartKey)
    sounding = original?.shifted(by: transpose)
    shapes = sounding?.shifted(by: -capo)
    self.transpose = transpose
    self.capo = capo
    self.numbers = numbers
  }

  /// Numbers need a key to count from.
  public var canNumber: Bool { original != nil }

  /// One chord as the settings show it. `key`: the key it counts from after a key change (the chart's own when nil).
  public func show(_ chord: String, key: String? = nil) -> String {
    let from = key.flatMap(Key.init) ?? original
    let spelled = from != nil && from != original ? from!.shifted(by: transpose).shifted(by: -capo) : shapes
    let one = { (part: String) -> String in
      if numbers, let from { return Chords.number(part, in: from) }
      // a number typed in the text is a chord in the key it counts from; then it moves like any other
      let named = from.flatMap { Chords.chord(fromNumber: part, in: $0) } ?? part
      return Chords.transpose(named, by: transpose - capo, flats: Chords.prefersFlats(spelled, chord: named))
    }
    // "5-G" is two chords one dash apart; text that is neither stays as typed
    return chord.split(separator: "-", omittingEmptySubsequences: false).map { one(String($0)) }.joined(separator: "-")
  }

  /// A key change's new key as it sounds now (moved with the chart).
  public func tag(_ key: String) -> String {
    Key(key).map { $0.shifted(by: transpose).name } ?? key
  }
}
