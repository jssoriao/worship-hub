import Foundation
import Testing
@testable import WorshipHubKit
// 10 s of silence at 8 kHz: the length the tests need, in a small file (a large one starved the timing tests)
private let wav = silentWAV(frames: 80_000, rate: 8000)
private let grid = beatGrid(gridRows(count: 8, down: [0, 4]), duration: 60)
private let chords = chordsFile(["[0, 2, 7, 0]", "[2, 4, 0, 1]"])
private let key = keyFile()
private func analysisObject(_ library: DeviceLibrary, _ id: String) async throws -> [String: Any] {
  let data = try #require(await library.analysisData(id))
  return try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
}
private func zip(_ files: [(String, Data)]) throws -> URL {
  var b = ZipBuilder()
  for (name, data) in files { b.add(name, data) }
  return try b.write(to: tempDir("bz").appendingPathComponent("in"))
}
@Suite struct BeatAndChordsImport {
  @Test func filesAtTheTopLevelAreUsedAndNamed() async throws {
    for name in ["beat_grid.json", "beat.json", "beats.json", "whatever.json"] {
      let source = try zip([("a.wav", wav), (name, grid), ("chords.json", chords), ("key_analysis.json", key)])
      let library = testLibrary()
      let plan = try await library.scan(.zip(source))
      #expect(plan.summary.hasSuffix(" · beat · chords"), "\(name) \(plan.summary)")
      plan.close()
      let (entry, report) = try await library.importZip(source, title: "T")
      #expect(report.beatsTaken && report.chordsTaken && report.skipped == 0, "\(name)")
      #expect(entry.bpm == 120 && entry.meter == 4 && entry.beats?.count == 8 && entry.downbeats == [0, 4], "\(name)")
      let stored = try #require(await library.entry(entry.id))
      #expect(stored.hasAnalysis && stored.music?.beats.count == 8)
      let object = try await analysisObject(library, entry.id)
      #expect(object["key"] as? String == "G major" && (object["chords"] as? [Any])?.count == 2 && (object["beats"] as? [Any])?.count == 8)
    }
  }
  @Test func theStemsFolderCountsAndAGroupFolderDoesNot() async throws {
    let library = testLibrary()
    let inStems = try zip([("stems/a.wav", wav), ("stems/beat_grid.json", grid)])
    let (a, ra) = try await library.importZip(inStems, title: "A")
    #expect(ra.beatsTaken && a.beats?.count == 8)
    let wrapped = try zip([("Song/a.wav", wav), ("Song/beats.json", grid), ("Song/chords.json", chords)])
    let (b, rb) = try await library.importZip(wrapped, title: "B")
    #expect(rb.beatsTaken && rb.chordsTaken && b.beats?.count == 8)
    let group = try zip([("drums/a.wav", wav), ("drums/beat_grid.json", grid), ("other/x.json", chords)])
    let (c, rc) = try await library.importZip(group, title: "C")
    #expect(!rc.beatsTaken && !rc.chordsTaken && c.beats == nil && rc.skipped == 2)
    #expect(await library.entry(c.id)?.hasAnalysis == false)
  }
  @Test func aFolderWorksLikeAZip() async throws {
    let source = tempDir("bf")
    try put(source.appendingPathComponent("a.wav"), wav)
    try put(source.appendingPathComponent("beat_grid.json"), grid)
    try put(source.appendingPathComponent("chords.json"), chords)
    try put(source.appendingPathComponent("deep/x/beat.json"), grid)
    let library = testLibrary()
    let plan = try await library.scan(.folder(source))
    #expect(plan.beatPreview?.summary == "120 bpm · 4/4 · 8 beats" && plan.chordsPreview?.summary == "2 chords")
    plan.close()
    let (entry, report) = try await library.importFolder(source, title: "F")
    #expect(report.beatsTaken && report.chordsTaken && entry.beats?.count == 8 && report.skipped == 1)
  }
  @Test func aRefusedFileIsNotUsedAndTheSongStillImports() async throws {
    let broken = beatGrid(gridRows(count: 6) + ["[0.1, 0]"])
    let source = try zip([("a.wav", wav), ("beat_grid.json", broken), ("chords.json", chordsFile(["[0, 1, 0, 9]"]))])
    let library = testLibrary()
    let plan = try await library.scan(.zip(source))
    #expect(!plan.summary.contains("beat") && !plan.summary.contains("chords"))
    #expect(plan.warnings.contains("beat_grid.json: That beat file has a mistake in it, so none of it was used. The song was added without it.") && plan.warnings.contains("chords.json: That chords file has a mistake in it, so none of it was used. The song was added without it."))
    #expect(plan.warnings.allSatisfy { !$0.contains("Try another file") })
    #expect(BeatFileError.badRow.localizedDescription.hasSuffix("Try another file.") && !BeatFileError.badRow.localizedDescription.contains("broken"))
    plan.close()
    let (entry, report) = try await library.importZip(source, title: "R")
    #expect(!report.beatsTaken && !report.chordsTaken && entry.beats == nil)
  }
  @Test func thePlainBeatFileBeatsAnyOtherJsonAndNonBeatJsonIsSkipped() async throws {
    let other = beatGrid(gridRows(count: 4, down: [0]), bpm: "90")
    let source = try zip([("a.wav", wav), ("aaa.json", other), ("beat_grid.json", grid), ("notes.json", Data("{\"x\": 1}".utf8))])
    let (entry, report) = try await testLibrary().importZip(source, title: "P")
    #expect(entry.bpm == 120 && report.beatsTaken)
  }
  @Test func beatsPastTheRealAudioAreTrimmedAtImport() async throws {
    // the stem is 10 s long: the song's own length decides, whatever the file says
    let long = beatGrid(gridRows(count: 30, down: [0, 4]), duration: 100)
    let (entry, _) = try await testLibrary().importZip(try zip([("a.wav", wav), ("beat_grid.json", long)]), title: "S")
    #expect(entry.beats?.last == 10000 && entry.beats?.count == 21)
  }
  @Test func aShortDeclaredDurationDoesNotDropTheBeatsBeforeTheRealLengthIsKnown() async throws {
    // the file says 0.2 s but the stem is 10 s: the scan keeps the beat file and the import trims by the real length
    let short = beatGrid(gridRows(count: 30, down: [0, 4]), duration: 0.2)
    let source = try zip([("a.wav", wav), ("beat_grid.json", short)])
    let library = testLibrary()
    let plan = try await library.scan(.zip(source))
    #expect(plan.summary.hasSuffix(" · beat") && plan.warnings.isEmpty)
    plan.close()
    let (entry, report) = try await library.importZip(source, title: "D")
    #expect(report.beatsTaken && entry.beats?.count == 21 && entry.beats?.last == 10000)
  }
  @Test func addReplaceRemoveABeatFileAndChords() async throws {
    let root = tempDir("lib")
    let library = testLibrary(root)
    let (entry, _) = try await library.importZip(try zip([("a.wav", wav)]), title: "N")
    #expect(await library.entry(entry.id)?.music == nil)
    let read = try BeatFile.read(grid)
    try await library.saveBeats(entry.id, read.set)
    #expect(await library.entry(entry.id)?.music == read.set)
    let again = try BeatFile.read(beatGrid(gridRows(count: 5, gap: 1, down: [0]), bpm: "60"))
    try await library.saveBeats(entry.id, again.set)
    #expect(await library.entry(entry.id)?.music?.beats.count == 5)
    try await library.saveBeats(entry.id, nil)
    let cleared = await library.entry(entry.id)?.music
    let clickBeats = await library.audio(entry.id)?.beats
    #expect(cleared == nil && clickBeats?.isEmpty == true)
    // chords: added with the song's beats in the file, replaced, removed
    try await library.saveBeats(entry.id, read.set)
    let first = try ChordsFile.read(chords, keyFile: key)
    try await library.saveChords(entry.id, first)
    #expect(await library.entry(entry.id)?.hasAnalysis == true)
    let stored = try await analysisObject(library, entry.id)
    #expect((stored["beats"] as? [Any])?.count == 8 && stored["bpm"] as? Double == 120)
    try await library.saveChords(entry.id, try ChordsFile.read(chordsFile(["[0, 1, 2, 0]"]), songKey: "D"))
    let replaced = try await analysisObject(library, entry.id)
    #expect((replaced["chords"] as? [Any])?.count == 1 && replaced["key"] as? String == "D")
    #expect(!listing(root.appendingPathComponent(entry.id)).contains { $0.hasSuffix(".tmp") })
    // beats changed after the chords: the analysis follows
    try await library.saveBeats(entry.id, nil)
    let unbeaten = try await analysisObject(library, entry.id)
    #expect((unbeaten["beats"] as? [Any])?.isEmpty == true && unbeaten["bpm"] as? Double == 0 && (unbeaten["chords"] as? [Any])?.count == 1)
    try await library.saveChords(entry.id, nil)
    let gone = await library.entry(entry.id)?.hasAnalysis
    let goneData = await library.analysisData(entry.id)
    #expect(gone == false && goneData == nil)
    try await library.saveChords(entry.id, nil)
    await #expect(throws: ImportError.damaged) { try await library.saveChords("dev_" + String(repeating: "z", count: 24), first) }
  }
  @Test func oldHandMadeBeatsKeepWorking() async throws {
    // a song saved by the removed beat tools: whole-ms beats, downbeats, a bpm and a meter of 2...16
    let library = testLibrary()
    let (entry, _) = try await library.importZip(try zip([("a.wav", wav)]), title: "Old")
    let old = BeatSet(bpm: 100, meter: 6, beats: [0, 600, 1200, 1800, 2400, 3000, 3600], downbeats: [0, 6])
    try await library.saveBeats(entry.id, old)
    let audio = try #require(await library.audio(entry.id))
    #expect(audio.beats.count == 7 && audio.beats.first?.downbeat == true && audio.bpm == 100)
  }
}
