import Foundation

/// A song's analysis (`analysis.json`): chords on the beat grid, sections, and lyrics with a time per word, as the web's
/// `src/web/lib/analysis.ts` reads it. Times here are seconds (the file stores milliseconds).
public struct Analysis: Sendable, Hashable {
  public enum Level: String, Sendable, CaseIterable { case basic, simple, complex }

  public struct Chord: Sendable, Hashable {
    public var t: Double
    public var end: Double
    public var basic: String
    public var simple: String
    public var complex: String
    /// the bass note when it is not the root ("" otherwise)
    public var bass: String
  }

  public struct Beat: Sendable, Hashable {
    public var t: Double
    /// beat in the bar: 1 starts a bar
    public var n: Int
  }

  public struct Word: Sendable, Hashable {
    public var w: String
    public var t: Double
    public var end: Double
    public var doubt: Double?
  }

  /// A chord placed by hand over letter `c` of word `w` (it starts at `t`).
  public struct Place: Sendable, Hashable {
    public var t: Double
    public var w: Int
    public var c: Int
  }

  public struct Line: Sendable, Hashable {
    public var t: Double
    public var end: Double
    public var words: [Word]
    public var places: [Place]?
  }

  public struct Section: Sendable, Hashable {
    public var t: Double
    public var end: Double
    public var label: String
  }

  /// One row as the song's editors laid it out (the web's LayoutRow).
  public enum LayoutRow: Sendable, Hashable {
    /// `section`: the start of the section it stands for; `.some(nil)`: a heading of its own; nil: saved before headings were tied
    case heading(label: String, section: Double??)
    case chords(starts: [Double])
    case line(index: Int, spots: [Place])
  }

  public struct KeyMarker: Sendable, Hashable {
    public var t: Double
    public var key: String
  }

  public var key: String
  public var bpm: Double
  public var beats: [Beat]
  public var chords: [Chord]
  public var sections: [Section]
  public var lines: [Line]
  /// bars of chords with no words on one row (2 when not set)
  public var barsPerLine: Int?
  public var layout: [LayoutRow]?
  public var keys: [KeyMarker]?
  /// an editor marked it finished: the chart is drawn from it, not from chart.pro
  public var chartReady: Bool

  public init(key: String = "", bpm: Double = 0, beats: [Beat] = [], chords: [Chord] = [], sections: [Section] = [], lines: [Line] = [],
    barsPerLine: Int? = nil, layout: [LayoutRow]? = nil, keys: [KeyMarker]? = nil, chartReady: Bool = false)
  {
    self.key = key
    self.bpm = bpm
    self.beats = beats
    self.chords = chords
    self.sections = sections
    self.lines = lines
    self.barsPerLine = barsPerLine
    self.layout = layout
    self.keys = keys
    self.chartReady = chartReady
  }

  /// Whether there are lyric lines (else there is little to follow by word).
  public var hasLyrics: Bool { lines.contains { !$0.words.isEmpty } }
}

// MARK: Reading the stored file

extension Analysis {
  /// The analysis from its stored JSON (as the web's parseAnalysis: anything that does not make sense is left out).
  public static func parse(_ data: Data) -> Analysis? {
    guard let raw = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
    return parse(raw)
  }

  public static func parse(_ raw: [String: Any]) -> Analysis {
    func rows(_ v: Any?) -> [[Any]] { (v as? [Any])?.compactMap { $0 as? [Any] } ?? [] }
    func num(_ v: Any?) -> Double? {
      guard let n = v as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID() else { return nil }
      let d = n.doubleValue
      return d.isFinite ? d : nil
    }
    func sec(_ v: Any?) -> Double { (num(v) ?? 0) / 1000 }
    func str(_ v: Any?) -> String { v as? String ?? "" }
    func count(_ v: Any?) -> Int? {
      guard let d = num(v), d >= 0, d == d.rounded() else { return nil }
      return Int(d)
    }
    var a = Analysis(key: str(raw["key"]), bpm: num(raw["bpm"]) ?? 0)
    a.beats = rows(raw["beats"]).map { Beat(t: sec($0.first), n: num($0.count > 1 ? $0[1] : nil).map { Int($0) }.flatMap { $0 == 0 ? nil : $0 } ?? 1) }
    a.chords = rows(raw["chords"]).map { c in
      let at = { (i: Int) in c.count > i ? c[i] : nil }
      return Chord(t: sec(at(0)), end: sec(at(1)), basic: str(at(2)), simple: str(at(3)), complex: str(at(4)), bass: str(at(5)))
    }
    a.sections = rows(raw["sections"]).map { s in
      let label = str(s.count > 2 ? s[2] : nil)
      return Section(t: sec(s.first), end: sec(s.count > 1 ? s[1] : nil), label: label.isEmpty ? "Section" : label)
    }
    a.lines = rows(raw["lines"]).map { l in
      let words = rows(l.count > 2 ? l[2] : nil).map { w in
        Word(w: str(w.first), t: sec(w.count > 1 ? w[1] : nil), end: sec(w.count > 2 ? w[2] : nil), doubt: num(w.count > 3 ? w[3] : nil).map { $0 / 100 })
      }
      let places = rows(l.count > 3 ? l[3] : nil).compactMap { p -> Place? in
        guard p.count >= 3, let t = num(p[0]), let w = num(p[1]), let c = num(p[2]) else { return nil }
        return Place(t: t / 1000, w: max(0, Int(w.rounded(.down))), c: max(0, Int(c.rounded(.down))))
      }
      return Line(t: sec(l.first), end: sec(l.count > 1 ? l[1] : nil), words: words, places: places.isEmpty ? nil : places)
    }
    if let bars = num(raw["barsPerLine"]), [1, 2, 4].contains(bars) { a.barsPerLine = Int(bars) }
    if let layout = raw["layout"] as? [Any] {
      var out: [LayoutRow] = []
      for case let r as [Any] in layout.prefix(2000) {
        let kind = r.first as? String
        if kind == "h", r.count > 1, let label = r[1] as? String {
          if r.count > 2, let s = num(r[2]) {
            out.append(.heading(label: label, section: .some(s / 1000)))
          } else if r.count > 2, let flag = r[2] as? Bool, flag == false {
            out.append(.heading(label: label, section: .some(nil)))
          } else {
            out.append(.heading(label: label, section: nil))
          }
        } else if kind == "c", r.count > 1, let starts = r[1] as? [Any] {
          let times = starts.compactMap(num)
          if times.count == starts.count { out.append(.chords(starts: times.map { $0 / 1000 })) }
        } else if kind == "l", r.count > 2, let line = count(r[1]), let spots = r[2] as? [Any] {
          let places = spots.prefix(20).compactMap { s -> Place? in
            guard let p = s as? [Any], p.count > 2, let t = num(p[0]), let w = count(p[1]), let c = count(p[2]) else { return nil }
            return Place(t: t / 1000, w: w, c: c)
          }
          out.append(.line(index: line, spots: places))
        }
      }
      if !out.isEmpty { a.layout = out }
    }
    if let keys = raw["keys"] as? [Any] {
      let markers = keys.prefix(100).enumerated().compactMap { (i, k) -> (Int, KeyMarker)? in
        guard let k = k as? [Any], k.count > 1, let t = num(k[0]), let name = k[1] as? String, let key = Key(name) else { return nil }
        return (i, KeyMarker(t: t / 1000, key: key.name))
      }
      // in time order, the stored order among equal times
      let sorted = markers.sorted { $0.1.t != $1.1.t ? $0.1.t < $1.1.t : $0.0 < $1.0 }.map(\.1)
      if !sorted.isEmpty { a.keys = sorted }
    }
    if let v = raw["chartReady"] as? NSNumber, CFGetTypeID(v) == CFBooleanGetTypeID() { a.chartReady = v.boolValue }
    return a
  }
}

// MARK: Rules shared with the views

extension Analysis {
  /// How close a marker's time must be to a chord's start to belong to it.
  static let keyEps = 0.05

  /// The marker that starts at the chord starting at `t`.
  public func keyMarker(at t: Double) -> KeyMarker? { keys?.first { abs($0.t - t) < Self.keyEps } }

  /// The key in force for the chord starting at `t`.
  public func key(at t: Double) -> String {
    var found = key
    for k in keys ?? [] where k.t <= t + Self.keyEps { found = k.key }
    return found
  }

  private static let noChord = try! NSRegularExpression(pattern: #"^(N|N\.C\.?|X)?$"#, options: [.caseInsensitive])

  /// A chord's name at a detail level, with its bass (G/B) except at the basic level; "" = no chord.
  public static func name(_ c: Chord?, _ level: Level) -> String {
    guard let c else { return "" }
    let own: String
    switch level {
    case .basic: own = c.basic
    case .simple: own = c.simple
    case .complex: own = c.complex
    }
    let name = !own.isEmpty ? own : !c.simple.isEmpty ? c.simple : c.basic
    if noChord.firstMatch(in: name, range: NSRange(name.startIndex..., in: name)) != nil { return "" }
    if level == .basic || c.bass.isEmpty { return name }
    guard let match = name.range(of: #"^[A-G][#b]?"#, options: .regularExpression) else { return name }
    let root = String(name[match])
    return root != c.bass ? "\(name)/\(c.bass)" : name
  }

  /// Index of the last item whose time is at or before `time` (-1 before the first); items sorted by time.
  static func index(at time: Double, in times: [Double]) -> Int {
    var lo = 0
    var hi = times.count - 1
    var found = -1
    while lo <= hi {
      let mid = (lo + hi) >> 1
      if times[mid] <= time + 1e-3 {
        found = mid
        lo = mid + 1
      } else {
        hi = mid - 1
      }
    }
    return found
  }

  /// Bars: the beats grouped from each beat 1 to the next.
  static func bars(_ beats: [Beat]) -> [[Beat]] {
    var bars: [[Beat]] = []
    for b in beats {
      if b.n == 1 || bars.isEmpty { bars.append([b]) } else { bars[bars.count - 1].append(b) }
    }
    return bars
  }

  private static func movedKey(_ name: String, _ semitones: Int) -> String {
    Key(name).map { $0.shifted(by: semitones).name } ?? name
  }

  /// The analysis as it reads when the song is played `semitones` higher (or lower): key, markers and chords moved.
  public func transposed(by semitones: Int) -> Analysis {
    guard semitones != 0 else { return self }
    let target = Key(key).map { $0.shifted(by: semitones) }
    let move = { (name: String) in name.isEmpty ? name : Chords.transpose(name, by: semitones, flats: Chords.prefersFlats(target, chord: name)) }
    var a = self
    a.key = target?.name ?? key
    if let keys, !keys.isEmpty { a.keys = keys.map { KeyMarker(t: $0.t, key: Self.movedKey($0.key, semitones)) } }
    a.chords = chords.map { Chord(t: $0.t, end: $0.end, basic: move($0.basic), simple: move($0.simple), complex: move($0.complex), bass: move($0.bass)) }
    return a
  }

  /// The chords as Nashville numbers, each counted from the key in force where it starts; the bass folded into the name.
  public func numbered() -> Analysis {
    guard let songKey = Key(key) else { return self }
    var a = self
    a.chords = chords.map { c in
      let k = Key(key(at: c.t)) ?? songKey
      let num = { (level: Level) -> String in
        let name = Self.name(c, level)
        return name.isEmpty ? "" : Chords.number(name, in: k)
      }
      return Chord(t: c.t, end: c.end, basic: num(.basic), simple: num(.simple), complex: num(.complex), bass: "")
    }
    return a
  }
}
