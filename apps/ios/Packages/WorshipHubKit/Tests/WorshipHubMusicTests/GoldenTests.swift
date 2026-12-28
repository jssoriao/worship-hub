import Foundation
import Testing
@testable import WorshipHubMusic

/// contracts/golden/chords.json: what the web app answers for the chord and chart rules (`pnpm golden` in apps/web). Every
/// case there must come out the same here.
private struct Golden: Decodable {
  struct KeyCase: Decodable {
    struct Out: Decodable { let tonic: Int; let minor: Bool; let name: String }
    let raw: String
    let key: Out?
  }
  struct Transpose: Decodable { let chord: String; let by: Int; let flats: Bool; let out: String }
  struct Respell: Decodable { let chord: String; let flats: Bool; let out: String }
  struct Number: Decodable { let chord: String; let key: String; let out: String }
  struct FromNumber: Decodable { let text: String; let key: String; let out: String? }
  struct Display: Decodable {
    let chartKey: String
    let transpose: Int
    let capo: Int
    let numbers: Bool
    let shown: [String]
    let inA: [String]
    let tag: String
  }
  struct ServiceShift: Decodable { let songKey: String; let serviceKey: String; let shift: Int? }
  struct ChartCase: Decodable { let name: String; let source: String; let chart: Chart }
  let keys: [KeyCase]
  let transpose: [Transpose]
  let respell: [Respell]
  let numbers: [Number]
  let fromNumbers: [FromNumber]
  let display: [Display]
  let serviceShift: [ServiceShift]
  let charts: [ChartCase]
}

private let golden: Golden = {
  // Tests/WorshipHubMusicTests -> repo root
  let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../../../../../contracts/golden/chords.json").standardized
  return try! JSONDecoder().decode(Golden.self, from: Data(contentsOf: root))
}()

@Suite struct SameAsTheWeb {
  @Test func keys() {
    for c in golden.keys {
      let key = Key(c.raw)
      #expect(key.map { [$0.tonic, $0.minor ? 1 : 0] } == c.key.map { [$0.tonic, $0.minor ? 1 : 0] }, "\(c.raw)")
      #expect(key?.name == c.key?.name, "\(c.raw)")
    }
  }

  @Test func transposing() {
    for c in golden.transpose { #expect(Chords.transpose(c.chord, by: c.by, flats: c.flats) == c.out, "\(c.chord) \(c.by) \(c.flats)") }
    for c in golden.respell { #expect(Chords.respell(c.chord, flats: c.flats) == c.out, "\(c.chord) \(c.flats)") }
  }

  @Test func numbers() {
    for c in golden.numbers { #expect(Chords.number(c.chord, in: Key(c.key)!) == c.out, "\(c.chord) in \(c.key)") }
    for c in golden.fromNumbers { #expect(Chords.chord(fromNumber: c.text, in: Key(c.key)!) == c.out, "\(c.text) in \(c.key)") }
  }

  @Test func display() {
    for c in golden.display {
      let d = ChordDisplay(chartKey: c.chartKey, transpose: c.transpose, capo: c.capo, numbers: c.numbers)
      let what = "\(c.chartKey) \(c.transpose) capo \(c.capo) numbers \(c.numbers)"
      #expect(["G", "D/F#", "Em7", "C", "5", "6m", "5-G", "N.C."].map { d.show($0) } == c.shown, "\(what)")
      #expect(["A", "E/G#", "4"].map { d.show($0, key: "A") } == c.inA, "\(what)")
      #expect(d.tag("A") == c.tag, "\(what)")
    }
  }

  @Test func serviceKeys() {
    for c in golden.serviceShift { #expect(Chords.serviceShift(songKey: c.songKey, serviceKey: c.serviceKey) == c.shift, "\(c.songKey) -> \(c.serviceKey)") }
  }

  @Test func charts() {
    for c in golden.charts { #expect(Chart.parse(c.source) == c.chart, "\(c.name)") }
  }
}
