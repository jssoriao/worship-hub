import Foundation

/// Chord charts in ChordPro: chords in [brackets] inside the lyrics, `{directives}` for the title, key, sections and the
/// cue that ties a section to the stems. The same reading as the web app (apps/web/src/web/lib/chart.ts), checked against
/// contracts/golden/chords.json.
///
/// Key changes: the first `{key: ...}` (before any chord, or while the chart has no key) is the chart's key. A later
/// `{key: A}` on its own line is a key change that starts at the next chord, which counts from the new key until the next.
public struct ChartSegment: Sendable, Hashable, Codable {
  public var chord: String
  public var text: String
  /// the key this chord counts from, from the first key change on
  public var key: String?
  /// a key change starts at this chord
  public var change: Bool?
}

public typealias ChartLine = [ChartSegment]

public struct ChartSection: Sendable, Hashable, Codable {
  public var label: String
  /// seconds into the song, when the section has a cue
  public var t: Double?
  public var lines: [ChartLine]
}

public struct Chart: Sendable, Hashable, Codable {
  public var title = ""
  public var artist = ""
  public var key = ""
  public var sections: [ChartSection] = []

  public init(title: String = "", artist: String = "", key: String = "", sections: [ChartSection] = []) {
    self.title = title
    self.artist = artist
    self.key = key
    self.sections = sections
  }

  /// What a line has: chords and words, only chords, or only words.
  public enum LineKind: Sendable { case chordsAndWords, chords, words }

  public static func kind(of line: ChartLine) -> LineKind {
    guard line.contains(where: { !$0.text.trimmingCharacters(in: .whitespaces).isEmpty }) else { return .chords }
    return line.contains(where: { !$0.chord.isEmpty }) ? .chordsAndWords : .words
  }

  /// "1:23.5", "83.5" -> seconds; nil when it is not a time.
  public static func time(_ value: String) -> Double? {
    guard let m = value.trimmingCharacters(in: .whitespaces).wholeMatch(of: /(?:(\d+):)?(\d+(?:\.\d+)?)/) else { return nil }
    return (m.1.flatMap { Double($0) }.map { $0 * 60 } ?? 0) + (Double(m.2) ?? 0)
  }

  /// The section playing at `t` seconds: the last whose cue is at or before it; nil before the first.
  public func activeSection(at t: Double) -> Int? {
    var active: Int?
    var best = -1.0
    for (i, s) in sections.enumerated() {
      if let cue = s.t, cue <= t + 0.05, cue >= best {
        best = cue
        active = i
      }
    }
    return active
  }

  private static let blockNames = ["sov": "Verse", "soc": "Chorus", "sob": "Bridge", "sot": "Tab", "sog": "Grid"]

  private static func parseLine(_ raw: String) -> ChartLine {
    var line: ChartLine = []
    var last = raw.startIndex
    var chord = ""
    for m in raw.matches(of: /\[([^\]]*)\]/) {
      let text = String(raw[last..<m.range.lowerBound])
      if !text.isEmpty || !chord.isEmpty { line.append(ChartSegment(chord: chord, text: text)) }
      chord = String(m.1).trimmingCharacters(in: .whitespaces)
      last = m.range.upperBound
    }
    let tail = String(raw[last...])
    if !tail.isEmpty || !chord.isEmpty { line.append(ChartSegment(chord: chord, text: tail)) }
    return line
  }

  public static func parse(_ source: String) -> Chart {
    var chart = Chart()
    var inBlock = false
    // key changes: the key chords count from after the first change, and a change waiting for the next chord
    var changed: String?
    var pending: String?
    var seenChord = false
    func open(_ label: String) { chart.sections.append(ChartSection(label: label, t: nil, lines: [])) }

    let text = source.hasPrefix("\u{FEFF}") ? String(source.dropFirst()) : source
    for raw in text.split(separator: "\n", omittingEmptySubsequences: false) {
      let line = String(raw.hasSuffix("\r") ? raw.dropLast() : raw).replacing(/\s+$/, with: "")
      if line.drop(while: { $0 == " " || $0 == "\t" }).hasPrefix("#") { continue }
      if let d = line.wholeMatch(of: /\s*\{\s*([A-Za-z_]+)\s*(?::\s*(.*?))?\s*\}\s*/) {
        let name = String(d.1).lowercased()
        let arg = d.2.map(String.init) ?? ""
        if name == "title" || name == "t" {
          chart.title = arg
        } else if name == "artist" {
          chart.artist = arg
        } else if name == "key" {
          if !seenChord || chart.key.isEmpty {
            chart.key = arg
          } else if let next = Key(arg) {
            let now = Key(changed ?? chart.key)
            if now != next { pending = next.name }
          }
        } else if name == "cue" {
          if let t = time(arg) {
            if chart.sections.isEmpty { open("") }
            chart.sections[chart.sections.count - 1].t = t
          }
        } else if name.hasPrefix("start_of_") || ["sov", "soc", "sob", "sot", "sog"].contains(name) {
          let kind = name.hasPrefix("start_of_") ? String(name.dropFirst(9)) : (blockNames[name] ?? name)
          open(arg.isEmpty ? kind.prefix(1).uppercased() + kind.dropFirst() : arg)
          inBlock = true
        } else if name.hasPrefix("end_of_") || ["eov", "eoc", "eob", "eot", "eog"].contains(name) {
          inBlock = false
        } else if (name == "comment" || name == "c") && !inBlock {
          open(arg)
        }
        continue
      }
      if line.trimmingCharacters(in: .whitespaces).isEmpty { continue }
      if chart.sections.isEmpty { open("") }
      var parsed = parseLine(line)
      for i in parsed.indices where !parsed[i].chord.isEmpty {
        seenChord = true
        if let next = pending {
          changed = next
          parsed[i].change = true
          pending = nil
        }
        if let changed { parsed[i].key = changed }
      }
      chart.sections[chart.sections.count - 1].lines.append(parsed)
    }
    return chart
  }
}
