import Foundation
import Testing
@testable import WorshipHubMusic

/// The sheets of contracts/golden/chords.json: rows the web's resolveRows makes from made-up analyses, which the port must
/// make the same (times within a microsecond).
@Suite struct SheetGolden {
  struct Case {
    let name: String
    let view: String
    let stored: [String: Any]
    let rows: [[String: Any]]
  }

  nonisolated(unsafe) static let cases: [Case] = {
    let file = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../../../../../contracts/golden/chords.json").standardized
    let json = try! JSONSerialization.jsonObject(with: Data(contentsOf: file)) as! [String: Any]
    return (json["sheets"] as! [[String: Any]]).map {
      Case(name: $0["name"] as! String, view: $0["view"] as! String, stored: $0["stored"] as! [String: Any], rows: $0["rows"] as! [[String: Any]])
    }
  }()

  private func close(_ a: Double, _ b: Any?) -> Bool {
    guard let b = (b as? NSNumber)?.doubleValue else { return false }
    return abs(a - b) < 1e-6
  }

  private func chordsMatch(_ chords: [TokenChord], _ want: [[String: Any]]) -> Bool {
    chords.count == want.count
      && zip(chords, want).allSatisfy { c, w in
        c.name == w["name"] as? String && c.at == w["at"] as? Int && close(c.t, w["t"]) && c.placed == w["placed"] as? Bool
      }
  }

  private func describe(_ row: SheetRow) -> String {
    switch row {
    case .section(let label, let t, let section): "section \(label) \(t) \(String(describing: section))"
    case .chords(let t, let chords, _): "chords \(t) \(chords)"
    case .line(let index, _, _, let tokens): "line \(index) " + tokens.map { $0.chords.map { "[\($0.name)@\($0.at)]" }.joined() + $0.w }.joined(separator: " ")
    }
  }

  private func matches(_ row: SheetRow, _ want: [String: Any]) -> Bool {
    switch row {
    case .section(let label, let t, let section):
      return want["kind"] as? String == "section" && label == want["label"] as? String && close(t, want["t"])
        && (section.map { close($0, want["section"]) } ?? (want["section"] == nil))
    case .chords(let t, let chords, let starts):
      let wantStarts = want["starts"] as? [Any] ?? []
      return want["kind"] as? String == "chords" && close(t, want["t"]) && chords == want["chords"] as? [String]
        && starts.count == wantStarts.count && zip(starts, wantStarts).allSatisfy { close($0, $1) }
    case .line(let index, let t, let end, let tokens):
      let wantTokens = want["tokens"] as? [[String: Any]] ?? []
      guard want["kind"] as? String == "line", index == want["index"] as? Int, close(t, want["t"]), close(end, want["end"]), tokens.count == wantTokens.count else { return false }
      return zip(tokens, wantTokens).allSatisfy { tk, w in
        let segs = w["segments"] as? [[String: Any]] ?? []
        return tk.w == w["w"] as? String && close(tk.t, w["t"]) && close(tk.end, w["end"]) && tk.doubt == w["doubt"] as? Bool
          && chordsMatch(tk.chords, w["chords"] as? [[String: Any]] ?? [])
          && tk.segments.count == segs.count
          && zip(tk.segments, segs).allSatisfy { s, ws in
            s.from == ws["from"] as? Int && s.text == ws["text"] as? String && chordsMatch(s.chords, ws["chords"] as? [[String: Any]] ?? [])
          }
      }
    }
  }

  @Test(arguments: SheetGolden.cases.indices)
  func makesTheSameRows(_ i: Int) {
    let c = Self.cases[i]
    var a = Analysis.parse(c.stored)
    switch c.view {
    case "up2": a = a.transposed(by: 2)
    case "numbers": a = a.numbered()
    default: break
    }
    let rows = a.rows(c.view == "basic" ? .basic : .simple)
    #expect(rows.count == c.rows.count, "\(c.name) \(c.view): \(rows.map(describe))")
    for (k, (row, want)) in zip(rows, c.rows).enumerated() {
      #expect(matches(row, want), "\(c.name) \(c.view) row \(k): \(describe(row)) vs \(want)")
    }
  }

  @Test func readsTheChartMark() {
    let byName = Dictionary(Self.cases.map { ($0.name, $0.stored) }, uniquingKeysWith: { a, _ in a })
    #expect(Analysis.parse(byName["layout"]!).chartReady)
    #expect(!Analysis.parse(byName["timing"]!).chartReady)
  }
}
