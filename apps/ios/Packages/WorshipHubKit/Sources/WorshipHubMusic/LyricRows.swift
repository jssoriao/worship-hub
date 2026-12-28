import Foundation

/// The rows of a song's sheet drawn from its analysis: section headings, rows of chords where nothing is sung, and the sung
/// lines with their chords over letters. A port of the web's `lyric-rows.ts` and `lyric-layout.ts` (checked against
/// contracts/golden/chords.json): the layout an editor made when there is one, else what the timing makes.
public struct TokenChord: Sendable, Hashable {
  public var name: String
  /// the letter it sits over (UTF-16 offset, as the web counts)
  public var at: Int
  /// when it starts (its id)
  public var t: Double
  public var placed: Bool
}

/// A sung word and the chords over it.
public struct Token: Sendable, Hashable {
  public var w: String
  public var t: Double
  public var end: Double
  public var chords: [TokenChord]
  public var doubt: Bool
}

/// A piece of a word with the chords over its first letter.
public struct Segment: Sendable, Hashable {
  public var from: Int
  public var text: String
  public var chords: [TokenChord]
}

public enum SheetRow: Sendable, Hashable {
  /// `section`: the start of the Chords-view section the heading stands for (nil: a heading of the layout only)
  case section(label: String, t: Double, section: Double?)
  /// `starts`: the start of the chord change behind each name
  case chords(t: Double, chords: [String], starts: [Double])
  case line(index: Int, t: Double, end: Double, tokens: [Token])

  public var t: Double {
    switch self {
    case .section(_, let t, _), .chords(let t, _, _), .line(_, let t, _, _): t
    }
  }

  var isSection: Bool {
    if case .section = self { return true }
    return false
  }
}

extension Token {
  /// The word cut where its chords sit: "Pagpapala" with a chord on letter 3 -> "Pag" (no chord), "papala" (the chord).
  public var segments: [Segment] {
    let units = Array(w.utf16)
    let slice = { (from: Int, to: Int) -> String in
      let a = min(max(0, from), units.count)
      let b = min(max(a, to), units.count)
      return String(decoding: units[a..<b], as: UTF16.self)
    }
    let starts = Array(Set(chords.map(\.at))).sorted()
    var out: [Segment] = []
    if starts.isEmpty || starts[0] > 0 { out.append(Segment(from: 0, text: slice(0, starts.first ?? units.count), chords: [])) }
    for (i, at) in starts.enumerated() {
      out.append(Segment(from: at, text: slice(at, i + 1 < starts.count ? starts[i + 1] : units.count), chords: chords.filter { $0.at == at }))
    }
    return out
  }
}

extension Analysis {
  /// a chord this much before a word (seconds) still belongs to it
  static let lead = 0.25
  /// a chord start in the layout and one in the song are the same chord when this close
  static let same = 0.002
  /// how far a heading starts before the section it opens still counts as inside it
  static let sectionSlack = 0.5

  /// The chord changes the sheet shows at a level: the same name again is not a change, unless a new key starts there.
  func lyricChanges(_ level: Level) -> [(t: Double, name: String)] {
    var changes: [(t: Double, name: String)] = []
    for c in chords {
      let name = Self.name(c, level)
      if name.isEmpty { continue }
      if let last = changes.last, last.name == name, keyMarker(at: c.t) == nil { continue }
      changes.append((c.t, name))
    }
    return changes
  }

  /// The index in `sections` of the section holding time `t` (the first when before them all).
  public func sectionIndex(at t: Double) -> Int {
    var found = 0
    for (i, s) in sections.enumerated() where s.t <= t + Self.sectionSlack { found = i }
    return found
  }

  /// The sheet's rows: the layout when the song has one, else what the timing makes.
  public func rows(_ level: Level) -> [SheetRow] {
    guard let layout, !layout.isEmpty else { return Self.headingFirst(buildRows(level)) }
    return Self.headingFirst(resolve(layout, level))
  }

  /// The first heading goes to the top: a chord before the first section (a pickup) is read under it.
  static func headingFirst(_ rows: [SheetRow]) -> [SheetRow] {
    guard let i = rows.firstIndex(where: \.isSection), i > 0 else { return rows }
    return [rows[i]] + rows[..<i] + rows[(i + 1)...]
  }

  private func tokens(of index: Int) -> [Token] {
    lines[index].words.map { Token(w: $0.w, t: $0.t, end: $0.end, chords: [], doubt: $0.doubt != nil) }
  }

  /// Which word a chord starting at `t` goes over: the one sounding then, or the next one.
  private static func word(for t: Double, in tokens: [Token]) -> Int {
    let k = tokens.indices.first { i in t < (i + 1 < tokens.count ? tokens[i + 1].t : .infinity) - lead && t >= tokens[i].t - lead }
    return k ?? (t < tokens[0].t ? 0 : tokens.count - 1)
  }

  private static func sortChords(_ tokens: inout [Token]) {
    for i in tokens.indices {
      tokens[i].chords = tokens[i].chords.enumerated().sorted { x, y in
        x.element.at != y.element.at ? x.element.at < y.element.at : x.element.t != y.element.t ? x.element.t < y.element.t : x.offset < y.offset
      }.map(\.element)
    }
  }

  // MARK: Built from the timing

  func buildRows(_ level: Level) -> [SheetRow] {
    let changes = lyricChanges(level)
    let sung = lines.enumerated().filter { !$0.element.words.isEmpty }
    var rows: [SheetRow] = []
    var ci = 0
    var si = 0
    func sectionsUpTo(_ t: Double) {
      while si < sections.count, sections[si].t <= t + 0.5 {
        let s = sections[si]
        si += 1
        rows.append(.section(label: s.label, t: s.t, section: s.t))
      }
    }
    let barStarts = Self.bars(beats).map { $0[0].t }
    let per = barsPerLine ?? 2
    let barOf = { (t: Double) in Self.index(at: t + Self.lead, in: barStarts) }
    func chordsUntil(_ t: Double) {
      var group: [String] = []
      var starts: [Double] = []
      var groupT = 0.0
      var firstBar = 0
      while ci < changes.count, changes[ci].t < t - Self.lead {
        let c = changes[ci]
        if si < sections.count, sections[si].t <= c.t + 0.5 {
          if !group.isEmpty { rows.append(.chords(t: groupT, chords: group, starts: starts)) }
          group = []
          starts = []
          sectionsUpTo(c.t)
        }
        if !group.isEmpty, !barStarts.isEmpty, Int((Double(barOf(c.t) - firstBar) / Double(per)).rounded(.down)) > 0 {
          rows.append(.chords(t: groupT, chords: group, starts: starts))
          group = []
          starts = []
        }
        if group.isEmpty {
          groupT = c.t
          firstBar = barOf(c.t)
        }
        group.append(c.name)
        starts.append(c.t)
        ci += 1
      }
      if !group.isEmpty { rows.append(.chords(t: groupT, chords: group, starts: starts)) }
    }
    for (index, line) in sung {
      chordsUntil(line.t)
      sectionsUpTo(line.t)
      var tokens = self.tokens(of: index)
      let sectionNext = si < sections.count ? sections[si].t : .infinity
      while ci < changes.count, changes[ci].t < line.end, changes[ci].t < sectionNext - 0.05 {
        let c = changes[ci]
        ci += 1
        if let place = line.places?.first(where: { abs($0.t - c.t) < 0.002 }), tokens.indices.contains(place.w) {
          let length = tokens[place.w].w.utf16.count
          tokens[place.w].chords.append(TokenChord(name: c.name, at: min(place.c, max(0, length - 1)), t: c.t, placed: true))
          continue
        }
        let k = Self.word(for: c.t, in: tokens)
        tokens[k].chords.append(TokenChord(name: c.name, at: 0, t: c.t, placed: false))
      }
      Self.sortChords(&tokens)
      rows.append(.line(index: index, t: line.t, end: line.end, tokens: tokens))
    }
    chordsUntil(.infinity)
    sectionsUpTo(.infinity)
    return rows
  }

  // MARK: The layout an editor made

  private final class Item {
    enum Kind { case heading, chords, line }
    let kind: Kind
    // a heading
    var label = ""
    /// what the layout stored: nil = not tied yet, .some(nil) = its own heading, a time = the section it stands for
    var stored: Double?? = nil
    var section: Double?
    var drop = false
    // a chord row
    var t0 = 0.0
    var starts: [Double] = []
    var found: [(t: Double, name: String)] = []
    // a line
    var index = 0
    var tokens: [Token] = []
    var spots: [Place] = []

    init(heading label: String, stored: Double??, section: Double? = nil) {
      kind = .heading
      self.label = label
      self.stored = stored
      self.section = section
    }
    init(chords starts: [Double], found: [(t: Double, name: String)] = []) {
      kind = .chords
      self.starts = starts
      t0 = starts.min() ?? 0
      self.found = found
    }
    init(line index: Int, tokens: [Token], spots: [Place]) {
      kind = .line
      self.index = index
      self.tokens = tokens
      self.spots = spots
    }
  }

  private func time(of item: Item) -> Double {
    switch item.kind {
    case .chords: item.t0
    case .line: lines[item.index].t
    case .heading: -.infinity
    }
  }

  /// Puts an item with a time among the rows: after the last row before it, ahead of the headings that open the row after it.
  private func insert(_ item: Item, at t: Double, into items: inout [Item]) {
    guard let next = items.firstIndex(where: { time(of: $0) > t }) else {
      items.append(item)
      return
    }
    var at = next
    while at > 0, items[at - 1].kind == .heading { at -= 1 }
    items.insert(item, at: at)
  }

  private func items(of layout: [LayoutRow]) -> [Item] {
    var items: [Item] = []
    var used = Set<Int>()
    for r in layout {
      switch r {
      case .heading(let label, let section):
        items.append(Item(heading: label, stored: section))
      case .chords(let starts):
        if !starts.isEmpty { items.append(Item(chords: starts)) }
      case .line(let index, let spots):
        guard lines.indices.contains(index), !lines[index].words.isEmpty, !used.contains(index) else { continue }
        used.insert(index)
        items.append(Item(line: index, tokens: tokens(of: index), spots: spots))
      }
    }
    for (index, line) in lines.enumerated() where !used.contains(index) && !line.words.isEmpty {
      insert(Item(line: index, tokens: tokens(of: index), spots: []), at: line.t, into: &items)
    }
    return items
  }

  private func linkSections(_ items: inout [Item]) {
    let secs = sections.enumerated().sorted { $0.element.t != $1.element.t ? $0.element.t < $1.element.t : $0.offset < $1.offset }.map(\.element)
    var linked = Set<Int>()
    let heads = items.filter { $0.kind == .heading }
    for h in heads {
      guard case .some(.some(let at)) = h.stored else { continue }
      guard let i = secs.indices.first(where: { !linked.contains($0) && abs(secs[$0].t - at) < Self.same }) else {
        h.drop = true
        continue
      }
      linked.insert(i)
      h.section = secs[i].t
      h.label = secs[i].label
    }
    let same = { (x: String, y: String) in x.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == y.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
    var from = 0
    for h in heads where h.stored == nil {
      guard let i = secs.indices.first(where: { $0 >= from && !linked.contains($0) && same(secs[$0].label, h.label) }) else { continue }
      linked.insert(i)
      from = i + 1
      h.section = secs[i].t
      h.label = secs[i].label
    }
    for (k, x) in secs.enumerated() where !linked.contains(k) {
      insert(Item(heading: x.label, stored: nil, section: x.t), at: x.t - Self.sectionSlack, into: &items)
    }
  }

  private func byTiming(_ c: (t: Double, name: String), _ items: inout [Item]) {
    for it in items where it.kind == .line {
      let line = lines[it.index]
      if c.t < line.t - Self.lead || c.t >= line.end { continue }
      let k = Self.word(for: c.t, in: it.tokens)
      it.tokens[k].chords.append(TokenChord(name: c.name, at: 0, t: c.t, placed: false))
      return
    }
    var into: Item?
    for i in items.indices {
      let it = items[i]
      if it.kind != .chords || c.t < it.t0 - Self.same { continue }
      let after = items[(i + 1)...].first { $0.kind != .heading }
      let until: Double =
        switch after?.kind {
        case nil, .heading: .infinity
        case .chords: after!.t0
        case .line: lines[after!.index].t - Self.lead
        }
      if c.t < until { into = it }
    }
    if let into {
      into.found.append(c)
    } else {
      insert(Item(chords: [c.t], found: [c]), at: c.t, into: &items)
    }
  }

  private func resolve(_ layout: [LayoutRow], _ level: Level) -> [SheetRow] {
    let changes = lyricChanges(level)
    var items = items(of: layout)
    linkSections(&items)
    var placed = Set<Int>()
    for (n, c) in changes.enumerated() {
      for it in items {
        if it.kind == .chords {
          if !it.starts.contains(where: { abs($0 - c.t) < Self.same }) { continue }
          it.found.append(c)
        } else if it.kind == .line {
          guard let spot = it.spots.first(where: { abs($0.t - c.t) < Self.same && it.tokens.indices.contains($0.w) }) else { continue }
          let length = it.tokens[spot.w].w.utf16.count
          it.tokens[spot.w].chords.append(TokenChord(name: c.name, at: min(spot.c, max(0, length - 1)), t: c.t, placed: true))
        } else {
          continue
        }
        placed.insert(n)
        break
      }
    }
    for (n, c) in changes.enumerated() where !placed.contains(n) { byTiming(c, &items) }
    var out: [SheetRow] = []
    for it in items {
      switch it.kind {
      case .chords:
        if it.found.isEmpty { continue }
        let order = it.found.enumerated().sorted { $0.element.t != $1.element.t ? $0.element.t < $1.element.t : $0.offset < $1.offset }.map(\.element)
        out.append(.chords(t: order[0].t, chords: order.map(\.name), starts: order.map(\.t)))
      case .line:
        var tokens = it.tokens
        Self.sortChords(&tokens)
        let line = lines[it.index]
        out.append(.line(index: it.index, t: line.t, end: line.end, tokens: tokens))
      case .heading:
        if !it.drop { out.append(.section(label: it.label, t: .nan, section: it.section)) }
      }
    }
    // a heading is as old as the row under it (the last one: the row above it)
    for i in out.indices {
      guard case .section(let label, _, let section) = out[i] else { continue }
      let next = out[(i + 1)...].first { !$0.isSection }
      let before = out[..<i].last { !$0.isSection }
      out[i] = .section(label: label, t: next?.t ?? before?.t ?? 0, section: section)
    }
    return out
  }
}
