import Foundation
import Testing
@testable import WorshipHubKit
/// The shared vectors in docs/native-apps.md ("Beat files"). All data here is made up.
func beatGrid(_ rows: [String], meter: Int? = 4, bpm: String? = "120", version: Int? = 1, duration: Double? = nil, extra: String = "") -> Data {
  var summary: [String] = []
  if let bpm { summary.append("\"displayBpm\": \(bpm)") }
  if let meter { summary.append("\"meter\": {\"numerator\": \(meter)}") }
  var top: [String] = []
  if let version { top.append("\"schemaVersion\": \(version)") }
  if let duration { top.append("\"audio\": {\"durationSeconds\": \(duration)}") }
  top.append("\"summary\": {\(summary.joined(separator: ","))}")
  top.append("\"beats\": [\(rows.joined(separator: ","))]")
  if !extra.isEmpty { top.append(extra) }
  return Data("{\(top.joined(separator: ","))}".utf8)
}
/// `count` beats from `first` seconds, every `gap` seconds; `down` are the indices flagged as bar starts
func gridRows(count: Int, first: Double = 0, gap: Double = 0.5, down: Set<Int> = [0]) -> [String] {
  (0..<count).map { "[\(first + Double($0) * gap), \(down.contains($0) ? 1 : 0), 0.9]" }
}
@Suite struct BeatsMath {
  @Test func meterLabels() {
    #expect([3, 4, 6, 12].map(Beats.meterLabel) == ["3/4", "4/4", "6/8", "12/8"])
    #expect(Beats.describe(bpm: 120, meter: 4) == "120 bpm · 4/4")
  }
}
@Suite struct BeatFileReading {
  @Test func aPlainGridReads() throws {
    let result = try BeatFile.read(beatGrid(gridRows(count: 9, first: 1.5, down: [0, 4, 8]), duration: 30, extra: "\"model\": \"x\", \"generatedAt\": \"then\""))
    #expect(result.set.beats == [1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000, 5500])
    #expect(result.set.downbeats == [0, 4, 8])
    #expect(result.set.bpm == 120 && result.set.meter == 4 && result.trimmed == 0)
    #expect(result.summary == "120 bpm · 4/4 · 9 beats")
    #expect(result.set.clickBeats.map(\.downbeat) == [true, false, false, false, true, false, false, false, true])
    #expect(result.set.barCounts == [1, 2, 3, 4, 1, 2, 3, 4, 1])
  }
  @Test func aPickupIsTheLastBeatsOfTheBarBeforeTheFirstDownbeat() throws {
    // two beats, then a downbeat at index 2: the pickup is beats 3 and 4 of the bar before it
    let result = try BeatFile.read(beatGrid(gridRows(count: 10, down: [2, 6])))
    #expect(result.set.downbeats == [2, 6])
    #expect(result.set.barCounts == [3, 4, 1, 2, 3, 4, 1, 2, 3, 4])
    // a pickup as long as the bar: its first beat starts a bar (as the server's reader counts)
    let full = try BeatFile.read(beatGrid(gridRows(count: 10, down: [4, 8])))
    #expect(full.set.downbeats == [0, 4, 8])
    // in 3/4 a pickup of 4 beats: the 4 before the downbeat are beats 3, 1, 2, 3
    let three = try BeatFile.read(beatGrid(gridRows(count: 10, down: [4]), meter: 3))
    #expect(three.set.barCounts == [3, 1, 2, 3, 1, 2, 3, 4, 5, 6])
    #expect(three.set.downbeats == [1, 4])
  }
  @Test func aGridWithNoDownbeatStartsABarOnItsFirstBeat() throws {
    let result = try BeatFile.read(beatGrid(gridRows(count: 9, down: [])))
    #expect(result.set.downbeats == [0, 4, 8])
  }
  @Test func beatsAfterTheEndAreTrimmedNotAnError() throws {
    let result = try BeatFile.read(beatGrid(gridRows(count: 20, down: [0, 4, 8, 12, 16]), duration: 5))
    #expect(result.set.beats.last == 5000 && result.trimmed == 9)
    // the song's own length wins over the file's
    let own = try BeatFile.read(beatGrid(gridRows(count: 20), duration: 100), duration: 3)
    #expect(own.set.beats.last == 3000 && own.trimmed == 13)
    // a broken row after the end still refuses the file
    #expect(throws: BeatFileError.badRow) { try BeatFile.read(beatGrid(gridRows(count: 5) + ["[-1, 0]"], duration: 1)) }
  }
  @Test func tempoAndMeter() throws {
    // no displayBpm: the median gap of the beats; no meter: 4
    let derived = try BeatFile.read(beatGrid(gridRows(count: 8), meter: nil, bpm: nil))
    #expect(derived.set.bpm == 120 && derived.set.meter == 4)
    let six = try BeatFile.read(beatGrid(gridRows(count: 12, down: [0, 6]), meter: 6, bpm: "60.004"))
    #expect(six.set.meter == 6 && six.set.bpm == 60 && six.summary == "60 bpm · 6/8 · 12 beats")
    let one = try BeatFile.read(beatGrid(gridRows(count: 4, down: [0, 1, 2, 3]), meter: 1))
    #expect(one.set.meter == 1)
  }
  @Test func everyKindOfBadRowRefusesTheWholeFile() {
    let good = gridRows(count: 6)
    let bad = ["[-0.5, 0]", "[\"x\", 0]", "[null, 0]", "[true, 0]", "[0.1, 2]", "[0.1, 0.5]", "[0.1, \"1\"]", "[0.1]", "[]", "5", "null", "{}", "\"s\"", "[0.1, true]"]
    for row in bad {
      #expect(throws: BeatFileError.badRow, "\(row)") { try BeatFile.read(beatGrid(good + [row])) }
      #expect(throws: BeatFileError.badRow, "first \(row)") { try BeatFile.read(beatGrid([row] + good)) }
    }
    // not increasing: equal, backwards, and closer than a millisecond
    for row in ["[2.5, 0]", "[1.0, 0]", "[2.5004, 0]"] {
      #expect(throws: BeatFileError.badRow, "\(row)") { try BeatFile.read(beatGrid(gridRows(count: 6) + [row])) }
    }
  }
  @Test func badMeterAndTempoRefuse() {
    for meter in [0, 17, -4, 100] { #expect(throws: BeatFileError.badMeter) { try BeatFile.read(beatGrid(gridRows(count: 6), meter: meter)) } }
    for text in ["\"4\"", "true", "4.5", "null"] {
      let data = Data("{\"beats\": [[0,1],[1,0],[2,0]], \"summary\": {\"meter\": {\"numerator\": \(text)}}}".utf8)
      #expect(throws: BeatFileError.badMeter, "\(text)") { try BeatFile.read(data) }
    }
    for meter in ["[]", "4", "null", "\"x\""] {
      let data = Data("{\"beats\": [[0,1],[1,0],[2,0]], \"summary\": {\"meter\": \(meter)}}".utf8)
      #expect(throws: BeatFileError.badMeter, "meter \(meter)") { try BeatFile.read(data) }
    }
    #expect(throws: BeatFileError.badMeter) { try BeatFile.read(Data("{\"beats\": [[0,1],[1,0],[2,0]], \"summary\": 5}".utf8)) }
    #expect(throws: BeatFileError.badTempo) { try BeatFile.read(Data("{\"beats\": [[0,1],[1,0],[2,0]], \"summary\": {\"displayBpm\": null}}".utf8)) }
    for bpm in ["29", "301", "0", "-120", "\"120\"", "true"] {
      #expect(throws: BeatFileError.badTempo, "\(bpm)") { try BeatFile.read(beatGrid(gridRows(count: 6), bpm: bpm)) }
    }
    // no tempo given and the beats are too far apart / too close to give a sane one
    #expect(throws: BeatFileError.badTempo) { try BeatFile.read(beatGrid(gridRows(count: 5, gap: 5), bpm: nil)) }
    #expect(throws: BeatFileError.badTempo) { try BeatFile.read(beatGrid(gridRows(count: 5, gap: 0.05), bpm: nil)) }
  }
  @Test func noUsableBeatsAndNotBeatFiles() {
    #expect(throws: BeatFileError.noBeats) { try BeatFile.read(beatGrid([])) }
    #expect(throws: BeatFileError.noBeats) { try BeatFile.read(beatGrid(["[1.0, 1]"])) }
    // everything is after the end
    #expect(throws: BeatFileError.noBeats) { try BeatFile.read(beatGrid(gridRows(count: 6, first: 10), duration: 5)) }
    #expect(throws: BeatFileError.notABeatFile) { try BeatFile.read(Data()) }
    #expect(throws: BeatFileError.notABeatFile) { try BeatFile.read(Data("[1,2,3]".utf8)) }
    #expect(throws: BeatFileError.notABeatFile) { try BeatFile.read(Data("{\"beats\": 5}".utf8)) }
    #expect(throws: BeatFileError.notABeatFile) { try BeatFile.read(Data("{\"chords\": []}".utf8)) }
    #expect(throws: BeatFileError.notABeatFile) { try BeatFile.read(beatGrid(gridRows(count: 6), version: 2)) }
    #expect(throws: BeatFileError.notABeatFile) { try BeatFile.read(beatGrid(gridRows(count: 6), version: nil).dropLast() + Data(",\"schemaVersion\": \"1\"}".utf8)) }
  }
  @Test func sizeAndCountCaps() {
    #expect(throws: BeatFileError.tooBig) { try BeatFile.read(Data(count: BeatFile.maxBytes + 1)) }
    let many = (0..<(Beats.maxBeats + 1)).map { "[\($0), 0]" }
    #expect(throws: BeatFileError.tooMany) { try BeatFile.read(beatGrid(many, bpm: "60")) }
    let limit = (0..<Beats.maxBeats).map { "[\(Double($0) * 0.2), 0]" }
    #expect((try? BeatFile.read(beatGrid(limit, bpm: "300"))) != nil)
  }
  @Test func nothingCrashes() {
    // junk of every shape, deep nesting, and random bytes: always a result or an error, never a crash
    var inputs: [Data] = ["", "{", "}", "null", "true", "0", "[[[[[[[[[[", "{\"beats\": [[[[[[[[[[[[[[[[[[[[[]]]]]]]]]]]]]]]]]]]]]}", "{\"beats\": [[0,1],[1,0]], \"summary\": 5}",
      "{\"beats\": [[0,1],[1,0]], \"summary\": {\"meter\": 5, \"displayBpm\": []}}", "{\"beats\": [[0,1],[1,0]], \"audio\": {\"durationSeconds\": \"x\"}}",
      "{\"beats\": [[1e308, 1],[1e308, 0]]}", "{\"beats\": [[9007199254740993, 1],[9007199254740994, 0]]}", "\u{FEFF}{\"beats\": [[0,1],[1,0]]}"].map { Data($0.utf8) }
    inputs.append(Data("{\"beats\": [".utf8) + Data(repeating: UInt8(ascii: "["), count: 5_000))
    var generator = SystemRandomNumberGenerator()
    for _ in 0..<120 { inputs.append(Data((0..<Int.random(in: 0..<200, using: &generator)).map { _ in UInt8.random(in: 0...255, using: &generator) })) }
    let tokens = ["{", "}", "[", "]", ",", ":", "\"beats\"", "\"summary\"", "\"meter\"", "1", "0", "-1", "1e400", "null", "true", "\"x\"", "0.5"]
    for _ in 0..<120 { inputs.append(Data((0..<Int.random(in: 1..<60, using: &generator)).map { _ in tokens.randomElement(using: &generator)! }.joined().utf8)) }
    for data in inputs { _ = try? BeatFile.read(data, duration: 10) }
  }
  @Test func candidatesAreJsonFiles() {
    #expect(BeatFile.isCandidate("beat_grid.json") && BeatFile.isCandidate("Beats.JSON"))
    #expect(!BeatFile.isCandidate("beats.txt") && !BeatFile.isCandidate("a.mp3") && !BeatFile.isCandidate("json"))
  }
}
