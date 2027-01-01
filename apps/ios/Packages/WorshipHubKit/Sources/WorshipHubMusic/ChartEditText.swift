import Foundation
/// What the chart editor puts into ChordPro text, as the web's ChartEditor does: a starter chart, a cue for the playhead, a key
/// change, a section heading and a chord, each at the cursor. Pure text in, text and cursor out.
public enum ChartEditText {
  /// The sections the editor offers, in the order a song usually has them.
  public static let sectionNames = ["Intro", "Verse", "Pre-Chorus", "Chorus", "Bridge", "Tag", "Instrumental", "Outro"]
  /// Every key a key change can go to: the majors, then the minors.
  public static let keys: [String] = [false, true].flatMap { minor in (0..<12).map { Key(tonic: $0, minor: minor).name } }
  /// The starter text of a new chart. `{key}` only when `key` is a key.
  public static func template(title: String, key: String?) -> String {
    let clean = title.replacingOccurrences(of: "}", with: "").components(separatedBy: .newlines).joined(separator: " ")
    var lines = ["{title: \(clean)}"]
    if let key, let parsed = Key(key) { lines.append("{key: \(parsed.name)}") }
    lines += [
      "{comment: Intro}", "[C] [G] [Am] [F]",
      "{start_of_verse: Verse 1}", "[C]Lyrics with [G]chords in brackets", "{end_of_verse}",
      "{start_of_chorus: Chorus}", "[F]Lyrics with [C]chords in brackets", "{end_of_chorus}",
    ]
    return lines.joined(separator: "\n")
  }
  /// `{cue: 1:05.3}` for a playhead at 65.3 s (0:00.0 for a negative or unknown time).
  public static func cue(_ seconds: Double) -> String {
    let t = seconds.isFinite ? max(0, seconds) : 0
    let tenths = Int((t * 10).rounded())
    return "{cue: \(tenths / 600):\(String(format: "%02d", tenths / 10 % 60)).\(tenths % 10)}"
  }
  public static func keyChange(_ key: String) -> String { "{key: \(key)}" }
  /// `{comment: Verse 2}` when the text already has a Verse 1; only verses are numbered.
  public static func heading(_ name: String, in text: String) -> String {
    guard name == "Verse" else { return "{comment: \(name)}" }
    let pattern = try! NSRegularExpression(pattern: #"\{(?:comment|c|start_of_verse|sov)\s*:\s*verse\b"#, options: [.caseInsensitive])
    let count = pattern.numberOfMatches(in: text, range: NSRange(text.startIndex..., in: text))
    return "{comment: Verse \(count + 1)}"
  }
  /// Puts `line` on its own line at `range` (replacing a selection): a line break before it unless the cursor starts a line,
  /// and one after it. Gives the new text and the cursor (after the inserted line).
  public static func insertLine(_ line: String, into text: String, replacing range: Range<String.Index>) -> (text: String, cursor: String.Index) {
    let before = text[..<range.lowerBound]
    let lead = before.isEmpty || before.hasSuffix("\n") ? "" : "\n"
    let insert = lead + line + "\n"
    var out = text
    let start = text.distance(from: text.startIndex, to: range.lowerBound)
    out.replaceSubrange(range, with: insert)
    return (out, out.index(out.startIndex, offsetBy: start + insert.count))
  }
  /// Puts `[]` at `range` with the cursor between the brackets, or wraps the selected text: `[G]`.
  public static func insertChord(into text: String, replacing range: Range<String.Index>) -> (text: String, cursor: String.Index) {
    let selected = String(text[range])
    var out = text
    let start = text.distance(from: text.startIndex, to: range.lowerBound)
    out.replaceSubrange(range, with: "[" + selected + "]")
    return (out, out.index(out.startIndex, offsetBy: start + 1 + selected.count + (selected.isEmpty ? 0 : 1)))
  }
}
