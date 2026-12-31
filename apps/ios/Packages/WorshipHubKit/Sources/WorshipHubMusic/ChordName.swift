import Foundation
extension Chords {
  /// Whether `text` is a chord name, strictly: a root (A-G, or a Nashville number 1-7, with # or b), a quality made of
  /// the usual chord words and digits, and an optional bass note. "Chorus", "Bridge" and "Verse 1" are not chords.
  public static func isChord(_ text: String) -> Bool {
    let name = text.trimmingCharacters(in: .whitespaces)
    guard !name.isEmpty, name.count <= 24 else { return false }
    let suffix = #"(?:maj|min|dim|aug|sus|add|alt|omit|no|M|m|[-+°ø]|[0-9]|[#b]|\(|\)|,)*"#
    let bass = #"(?:/(?:[A-G]|[1-7])[#b]?)?"#
    let pattern = "^(?:[A-G][#b]?|[b#]?[1-7])\(suffix)\(bass)$"
    return name.range(of: pattern, options: .regularExpression) != nil
  }
}
/// What kind of text a chart is: ChordPro (chords in brackets, or directives) or plain text shown as typed.
public enum ChartText {
  /// Plain: no `{directive}` and no bracket that holds a chord. `[Verse 1]` and `[Chorus]` headings alone stay plain.
  public static func isPlain(_ text: String) -> Bool {
    let directive = /^\s*\{[^}]*\}\s*$/
    for raw in text.split(separator: "\n", omittingEmptySubsequences: true) {
      let line = String(raw)
      if line.wholeMatch(of: directive) != nil { return false }
      for match in line.matches(of: /\[([^\]]*)\]/) where Chords.isChord(String(match.1)) { return false }
    }
    return true
  }
  /// How many chords the text has (brackets that are chords) and its sections, for the preview line.
  public static func summary(_ text: String) -> String {
    if isPlain(text) { return "Plain text: shown as typed" }
    let chart = Chart.parse(text)
    var chords = 0
    for section in chart.sections { for line in section.lines { chords += line.filter { !$0.chord.isEmpty && Chords.isChord($0.chord) }.count } }
    let sections = chart.sections.filter { !$0.label.isEmpty }.count
    var parts = ["\(chords) chord\(chords == 1 ? "" : "s")"]
    if sections > 0 { parts.append("\(sections) section\(sections == 1 ? "" : "s")") }
    if !chart.key.isEmpty { parts.append("key \(chart.key)") }
    return parts.joined(separator: ", ")
  }
}
