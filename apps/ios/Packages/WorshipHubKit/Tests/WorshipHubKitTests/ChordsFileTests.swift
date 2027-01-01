import Foundation
import Testing
@testable import WorshipHubKit
/// Made-up chords files. Qualities are the names the reader knows, in a made-up order.
let testQualities = "[\"maj\",\"min\",\"7\",\"maj7\",\"min7\",\"hdim7\",\"foo\"]"
func chordsFile(_ rows: [String], qualities: String? = testQualities, duration: Double? = nil, extra: String = "") -> Data {
  var top: [String] = []
  if let qualities { top.append("\"qualities\": \(qualities)") }
  if let duration { top.append("\"audio\": {\"durationSeconds\": \(duration)}") }
  top.append("\"chords\": [\(rows.joined(separator: ","))]")
  if !extra.isEmpty { top.append(extra) }
  return Data("{\(top.joined(separator: ","))}".utf8)
}
func keyFile(name: String = "G major", pitchClass: Int = 7, mode: String = "major") -> Data {
  Data("{\"summary\": {\"key\": {\"name\": \"\(name)\", \"pitchClass\": \(pitchClass), \"mode\": \"\(mode)\"}}}".utf8)
}
@Suite struct ChordsFileReading {
  private let rows = ["[0, 2, 7, 0, 0.9]", "[2, 4, 6, 1]", "[4, 6, 10, 2]", "[6, 8, -1, 0]", "[8, 10, 0, 4]", "[10, 12, 11, 5]", "[12, 14, 1, 6]", "[14, 16, 3, 3]"]
  @Test func sharpsWithoutAKey() throws {
    let result = try ChordsFile.read(chordsFile(rows))
    #expect(result.chords.map(\.simple) == ["G", "F#m", "A#7", "N", "Cm7", "Bm7b5", "C#", "D#maj7"])
    #expect(result.chords.map(\.basic) == ["G", "F#m", "A#", "N", "Cm", "Bdim", "C#", "D#"])
    #expect(result.chords.map(\.complex) == result.chords.map(\.simple))
    #expect(result.chords[0].start == 0 && result.chords[0].end == 2000 && result.chords[1].start == 2000)
    #expect(result.key == "" && result.summary == "7 chords")
  }
  @Test func spellingFollowsTheKeyFileThenTheSongsKey() throws {
    // F major: flats
    let f = try ChordsFile.read(chordsFile(rows), keyFile: keyFile(name: "F major", pitchClass: 5))
    #expect(f.chords.map(\.simple) == ["G", "Gbm", "Bb7", "N", "Cm7", "Bm7b5", "Db", "Ebmaj7"])
    #expect(f.key == "F major" && f.summary == "7 chords · key F major")
    // D minor is F major's relative: flats
    let d = try ChordsFile.read(chordsFile(rows), keyFile: keyFile(name: "D minor", pitchClass: 2, mode: "minor"))
    #expect(d.chords[2].simple == "Bb7")
    // E minor is G major's relative: sharps
    let e = try ChordsFile.read(chordsFile(rows), keyFile: keyFile(name: "E minor", pitchClass: 4, mode: "minor"))
    #expect(e.chords[2].simple == "A#7")
    // the key file beats the song's key; the song's key beats nothing
    #expect(try ChordsFile.read(chordsFile(rows), keyFile: keyFile(pitchClass: 7), songKey: "F").chords[2].simple == "A#7")
    let typed = try ChordsFile.read(chordsFile(rows), songKey: "Eb")
    #expect(typed.chords[2].simple == "Bb7" && typed.key == "Eb")
    #expect(try ChordsFile.read(chordsFile(rows), songKey: "Ebm").chords[2].simple == "Bb7")   // Ebm is Gb major's relative
    #expect(try ChordsFile.read(chordsFile(rows), songKey: "not a key").chords[2].simple == "A#7")
    // a key file that can't be used is ignored
    #expect(try ChordsFile.read(chordsFile(rows), keyFile: Data("{\"summary\":{\"key\":{\"pitchClass\":14,\"mode\":\"major\"}}}".utf8), songKey: "F").chords[2].simple == "Bb7")
    // the flat keys of the server's rule
    for (pitch, flat) in [(5, true), (10, true), (3, true), (8, true), (1, true), (6, true), (0, false), (2, false), (7, false), (9, false), (4, false), (11, false)] {
      let r = try ChordsFile.read(chordsFile(["[0, 1, 10, 0]"]), keyFile: keyFile(pitchClass: pitch))
      #expect(r.chords[0].simple == (flat ? "Bb" : "A#"), "\(pitch)")
    }
  }
  @Test func unknownQualityIsTheBareRootAndNoChordNeedsNoQuality() throws {
    let r = try ChordsFile.read(chordsFile(["[0, 1, 2, 6]", "[1, 2, -1, 99]", "[2, 3, 2, 0]"]))
    #expect(r.chords.map(\.simple) == ["D", "N", "D"])
  }
  @Test func chordsAfterTheEndAreTrimmedNotAnError() throws {
    let r = try ChordsFile.read(chordsFile(rows, duration: 9))
    #expect(r.chords.count == 5 && r.trimmed == 3)
    #expect(try ChordsFile.read(chordsFile(rows, duration: 100), duration: 5).chords.count == 3)
    #expect(throws: ChordsFileError.badRow) { try ChordsFile.read(chordsFile(rows + ["[20, 10, 0, 0]"], duration: 9)) }
  }
  @Test func everyKindOfBadRowRefusesTheWholeFile() {
    let bad = ["[-1, 2, 0, 0]", "[5, -2, 0, 0]", "[\"a\", 2, 0, 0]", "[null, 2, 0, 0]", "[true, 2, 0, 0]", "[5, 7, 12, 0]", "[5, 7, -2, 0]", "[5, 7, 0.5, 0]", "[5, 7, \"x\", 0]",
      "[5, 7, 0, 7]", "[5, 7, 0, -1]", "[5, 7, 0, 1.5]", "[5, 7, 0, \"m\"]", "[5, 7, 0]", "[0, 2]", "[]", "7", "null", "{}",
      "[3, 3, 0, 0]", "[3, 2, 0, 0]", "[3, 3.0004, 0, 0]"]
    let good = ["[0, 1, 0, 0]", "[1, 2, 2, 1]"]
    for row in bad {
      // placed after two good rows (time 3 onward) and first
      #expect(throws: ChordsFileError.badRow, "\(row)") { try ChordsFile.read(chordsFile(good + [row])) }
    }
    for row in ["[-1, 2, 0, 0]", "[5, 7, 12, 0]", "[5, 7, 0, 7]"] { #expect(throws: ChordsFileError.badRow, "first \(row)") { try ChordsFile.read(chordsFile([row] + good)) } }
    // starts that do not increase
    #expect(throws: ChordsFileError.badRow) { try ChordsFile.read(chordsFile(good + ["[1, 3, 0, 0]"])) }
    #expect(throws: ChordsFileError.badRow) { try ChordsFile.read(chordsFile(good + ["[0.5, 3, 0, 0]"])) }
    // a root with no quality list
    #expect(throws: ChordsFileError.badRow) { try ChordsFile.read(chordsFile(good, qualities: nil)) }
  }
  @Test func badQualitiesNoChordsAndNotChordsFiles() {
    for q in ["5", "\"x\"", "[1, 2]", "[\"maj\", null]", "{}", "[" + (0..<65).map { _ in "\"maj\"" }.joined(separator: ",") + "]"] {
      #expect(throws: ChordsFileError.badQualities, "\(q)") { try ChordsFile.read(chordsFile(["[0, 1, 0, 0]"], qualities: q)) }
    }
    #expect(throws: ChordsFileError.noChords) { try ChordsFile.read(chordsFile([])) }
    #expect(throws: ChordsFileError.noChords) { try ChordsFile.read(chordsFile(["[0, 1, -1, 0]", "[1, 2, -1, 0]"])) }
    #expect(throws: ChordsFileError.noChords) { try ChordsFile.read(chordsFile(["[10, 11, 0, 0]"], duration: 5)) }
    #expect(throws: ChordsFileError.notAChordsFile) { try ChordsFile.read(Data()) }
    #expect(throws: ChordsFileError.notAChordsFile) { try ChordsFile.read(Data("[]".utf8)) }
    #expect(throws: ChordsFileError.notAChordsFile) { try ChordsFile.read(Data("{\"chords\": 3}".utf8)) }
    #expect(throws: ChordsFileError.notAChordsFile) { try ChordsFile.read(beatGrid(gridRows(count: 4))) }
    #expect(throws: ChordsFileError.notAChordsFile) { try ChordsFile.read(chordsFile(["[0, 1, 0, 0]"], extra: "\"schemaVersion\": 2")) }
  }
  @Test func capsAndRecognition() {
    #expect(throws: ChordsFileError.tooBig) { try ChordsFile.read(Data(count: ChordsFile.maxBytes + 1)) }
    let many = (0..<(ChordsFile.maxChords + 1)).map { "[\($0), \($0 + 1), 0, 0]" }
    #expect(throws: ChordsFileError.tooMany) { try ChordsFile.read(chordsFile(many)) }
    #expect(ChordsFile.recognises(chordsFile(["[0, 1, 0, 0]"])) && ChordsFile.recognises(chordsFile([])))
    #expect(!ChordsFile.recognises(beatGrid(gridRows(count: 3))) && !ChordsFile.recognises(keyFile()) && !ChordsFile.recognises(Data("x".utf8)))
    #expect(ChordsFile.keyInfo(keyFile(pitchClass: 3, mode: "minor")) == .init(name: "G major", pitchClass: 3, minor: true))
    #expect(ChordsFile.keyInfo(chordsFile([])) == nil && ChordsFile.keyInfo(keyFile(pitchClass: -1)) == nil && ChordsFile.keyInfo(Data("{".utf8)) == nil)
  }
  @Test func nothingCrashes() {
    var inputs: [Data] = ["", "{", "{\"chords\": [[[[[[[[[[[[[[[[]]]]]]]]]]]]]]]]}", "{\"chords\": [[0,1,0,0]], \"qualities\": [[]]}", "{\"chords\": [[1e308,1e309,0,0]]}",
      "{\"chords\": [[0,1,9007199254740993,0]], \"qualities\": [\"maj\"]}", "{\"chords\": [[0,1,0,9e18]], \"qualities\": [\"maj\"]}", "{\"summary\": {\"key\": 5}}"].map { Data($0.utf8) }
    var generator = SystemRandomNumberGenerator()
    for _ in 0..<120 { inputs.append(Data((0..<Int.random(in: 0..<200, using: &generator)).map { _ in UInt8.random(in: 0...255, using: &generator) })) }
    let tokens = ["{", "}", "[", "]", ",", ":", "\"chords\"", "\"qualities\"", "\"maj\"", "1", "0", "-1", "11", "12", "null", "true", "\"x\"", "0.5"]
    for _ in 0..<120 { inputs.append(Data((0..<Int.random(in: 1..<60, using: &generator)).map { _ in tokens.randomElement(using: &generator)! }.joined().utf8)) }
    for data in inputs {
      _ = try? ChordsFile.read(data, keyFile: data, songKey: String(decoding: data, as: UTF8.self), duration: 10)
      _ = ChordsFile.keyInfo(data)
      _ = ChordsFile.recognises(data)
    }
  }
  @Test func theStoredAnalysisHasTheChurchShape() throws {
    let chords = try ChordsFile.read(chordsFile(["[0, 2, 7, 0]", "[2, 4, -1, 0]", "[4, 6, 0, 4]"]), keyFile: keyFile())
    let beats = BeatSet(bpm: 120, meter: 4, beats: [0, 500, 1000, 1500, 2000], downbeats: [1])
    let object = try #require(JSONSerialization.jsonObject(with: DeviceAnalysis.data(chords: chords, beats: beats)) as? [String: Any])
    #expect(object["v"] as? Int == 1 && object["key"] as? String == "G major" && object["bpm"] as? Double == 120)
    #expect(object["beats"] as? [[Int]] == [[0, 4], [500, 1], [1000, 2], [1500, 3], [2000, 4]])
    #expect((object["chords"] as? [[Any]])?.count == 3)
    let first = try #require((object["chords"] as? [[Any]])?.first)
    #expect(first[0] as? Int == 0 && first[1] as? Int == 2000 && first[2] as? String == "G" && first[3] as? String == "G" && first[5] as? String == "")
    #expect((object["sections"] as? [Any])?.isEmpty == true && (object["lines"] as? [Any])?.isEmpty == true)
    let without = try #require(JSONSerialization.jsonObject(with: DeviceAnalysis.data(chords: chords, beats: nil)) as? [String: Any])
    #expect((without["beats"] as? [Any])?.isEmpty == true && without["bpm"] as? Double == 0)
  }
}
