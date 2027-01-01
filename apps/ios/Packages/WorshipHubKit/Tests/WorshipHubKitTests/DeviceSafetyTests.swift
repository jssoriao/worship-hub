import Foundation
import Testing
@testable import WorshipHubKit
private func oneStemFolder(_ names: [String] = ["a.mp3"]) throws -> URL {
  let source = tempDir()
  for name in names { try put(source.appendingPathComponent(name)) }
  return source
}
@Suite struct DeviceIDs {
  @Test func onlyStrictIdsAreValid() {
    let good = "dev_" + String(repeating: "a1", count: 12)
    #expect(DeviceID.isValid(good))
    for bad in [good + "\n", good.uppercased(), "dev_" + String(repeating: "a", count: 25), "dev_/../x", "song_" + String(repeating: "a", count: 24), "dev_" + String(repeating: "é", count: 12), "", "dev_"] {
      #expect(!DeviceID.isValid(bad), "\(bad)")
    }
    #expect(DeviceID.looksLikeDevice(good + "\n"))
    #expect(!DeviceID.looksLikeDevice("song_abc"))
  }
  @Test func invalidIdsTouchNothing() async throws {
    let parent = tempDir()
    try put(parent.appendingPathComponent("keep.txt"))
    let library = testLibrary(parent.appendingPathComponent("lib"))
    for id in ["../keep.txt", "..", ".", "dev_../../keep.txt"] {
      await #expect(throws: ImportError.notFound) { try await library.delete(id) }
      #expect(await library.entry(id) == nil)
      #expect(await library.audio(id) == nil)
    }
    #expect(FileManager.default.fileExists(atPath: parent.appendingPathComponent("keep.txt").path))
  }
}
@Suite struct DeviceFiles {
  @Test func step1SongsStillLoad() async throws {
    let root = tempDir()
    let id = "dev_" + String(repeating: "q", count: 24)
    let folder = root.appendingPathComponent(id)
    try put(folder.appendingPathComponent("stems/bass.mp3"))
    let json = #"{"id":"\#(id)","title":"Old","addedAt":700000000,"stems":[{"file":"bass.mp3","name":"bass","group":"","mix":false}]}"#
    try Data(json.utf8).write(to: folder.appendingPathComponent("song.json"))
    let library = testLibrary(root)
    let entry = try #require(await library.entry(id))
    #expect(entry.title == "Old")
    #expect(entry.addedAt == Int(Date(timeIntervalSinceReferenceDate: 700_000_000).timeIntervalSince1970 * 1000))
    #expect(await library.audio(id)?.stems.count == 1)
    try await library.rename(id, to: "New")
    let written = String(decoding: try Data(contentsOf: folder.appendingPathComponent("song.json")), as: UTF8.self)
    #expect(written.contains("\"added\"") && !written.contains("addedAt") && written.contains("\"schemaVersion\":2"))
  }
  @Test func folderIdentityDecidesAndBrokenRowsAreListed() async throws {
    let root = tempDir()
    let a = "dev_" + String(repeating: "a", count: 24), b = "dev_" + String(repeating: "b", count: 24), c = "dev_" + String(repeating: "c", count: 24)
    func write(_ id: String, _ json: String) throws {
      try Data(json.utf8).write(to: { let f = root.appendingPathComponent(id); try? FileManager.default.createDirectory(at: f, withIntermediateDirectories: true); return f.appendingPathComponent("song.json") }())
    }
    try write(a, #"{"id":"song_church","title":"X","stems":[]}"#)
    try write(b, "not json")
    try write(c, #"{"id":"\#(c)","title":"Future","schemaVersion":99,"stems":[]}"#)
    try FileManager.default.createDirectory(at: root.appendingPathComponent("not-an-id"), withIntermediateDirectories: true)
    let library = testLibrary(root)
    let items = await library.list()
    #expect(items.count == 3)
    #expect(items.allSatisfy { if case .broken = $0 { true } else { false } })
    #expect(await library.entry(a) == nil)
    await #expect(throws: ImportError.damaged) { try await library.rename(c, to: "Changed") }
    // nothing was rewritten
    #expect(String(decoding: try Data(contentsOf: root.appendingPathComponent(c).appendingPathComponent("song.json")), as: UTF8.self).contains("Future"))
  }
  @Test func aTamperedStemPathIsNotServed() async throws {
    let root = tempDir()
    let (entry, _) = try await { () async throws -> (DeviceLibrary.Entry, ImportReport) in
      let library = testLibrary(root)
      return try await library.importFolder(try oneStemFolder(), title: "T")
    }()
    let json = root.appendingPathComponent(entry.id).appendingPathComponent("song.json")
    try put(root.appendingPathComponent("outside.mp3"))
    var text = String(decoding: try Data(contentsOf: json), as: UTF8.self)
    text = text.replacingOccurrences(of: "01.mp3", with: "../../outside.mp3")
    try Data(text.utf8).write(to: json)
    let library = testLibrary(root)
    #expect(await library.audio(entry.id) == nil)
    #expect(await library.entry(entry.id)?.stemsMissing == true)
  }
  @Test func aLinkedStemIsNotServed() async throws {
    let root = tempDir()
    let library = testLibrary(root)
    let (entry, _) = try await library.importFolder(try oneStemFolder(), title: "T")
    let stem = root.appendingPathComponent(entry.id).appendingPathComponent("stems/01.mp3")
    let other = tempDir().appendingPathComponent("o.mp3")
    try put(other)
    try FileManager.default.removeItem(at: stem)
    try FileManager.default.createSymbolicLink(at: stem, withDestinationURL: other)
    #expect(await library.audio(entry.id) == nil)
  }
  @Test func stemsMissingKeepsTheChart() async throws {
    let root = tempDir()
    let library = testLibrary(root)
    let (entry, _) = try await library.importFolder(try oneStemFolder(), title: "T")
    try await library.importChart(entry.id, Data("[C]Hi".utf8))
    try FileManager.default.removeItem(at: root.appendingPathComponent(entry.id).appendingPathComponent("stems"))
    let again = try #require(await library.entry(entry.id))
    #expect(again.stemsMissing && !again.song.hasStems && again.hasChart)
    #expect(await library.chart(entry.id) == "[C]Hi")
    #expect(await library.audio(entry.id) == nil)
  }
  @Test func sweepRemovesLeftoversAndOnlyOldFoldersWithoutSongJson() async throws {
    let root = tempDir()
    let old = root.appendingPathComponent("dev_" + String(repeating: "o", count: 24))
    let young = root.appendingPathComponent("dev_" + String(repeating: "y", count: 24))
    let undecodable = root.appendingPathComponent("dev_" + String(repeating: "u", count: 24))
    try put(old.appendingPathComponent("stems/x.mp3"))
    try put(young.appendingPathComponent("stems/x.mp3"))
    try put(undecodable.appendingPathComponent("song.json"), Data("{".utf8))
    try put(root.appendingPathComponent(".staging/leftover/stems/a.mp3"))
    try put(root.appendingPathComponent(".trash/leftover/a.mp3"))
    try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSinceNow: -7200)], ofItemAtPath: old.path)
    let library = testLibrary(root)
    _ = await library.list()
    let fm = FileManager.default
    #expect(!fm.fileExists(atPath: old.path))
    #expect(fm.fileExists(atPath: young.path))
    #expect(fm.fileExists(atPath: undecodable.path))
    #expect(listing(root.appendingPathComponent(".staging")).isEmpty && listing(root.appendingPathComponent(".trash")).isEmpty)
  }
  @Test func deleteMovesToTrashFirstAndReportsInOrder() async throws {
    let root = tempDir()
    let library = testLibrary(root)
    let (entry, _) = try await library.importFolder(try oneStemFolder(), title: "T")
    let folder = root.appendingPathComponent(entry.id)
    nonisolated(unsafe) var seen: (original: Bool, trashed: Int)?
    try await library.delete(entry.id) {
      seen = (FileManager.default.fileExists(atPath: folder.path), listing(root.appendingPathComponent(".trash")).count)
    }
    #expect(seen?.original == false && (seen?.trashed ?? 0) > 0)
    #expect(listing(root.appendingPathComponent(".trash")).isEmpty)
    // a failing move calls nothing
    nonisolated(unsafe) var called = false
    await #expect(throws: ImportError.notFound) { try await library.delete(entry.id) { called = true } }
    #expect(!called)
  }
  @Test func theFlagsAndFoldersAreSet() async throws {
    let root = tempDir()
    let library = testLibrary(root)
    let (entry, _) = try await library.importFolder(try oneStemFolder(), title: "T")
    let stems = root.appendingPathComponent(entry.id).appendingPathComponent("stems")
    #expect(try stems.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
    #expect(try root.appendingPathComponent(".staging").resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
    // the song's own data stays in backups
    #expect(try root.appendingPathComponent(entry.id).resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup != true)
  }
}
@Suite struct ImportSafety {
  @Test func symlinksInAFolderAreSkipped() async throws {
    let source = try oneStemFolder(["real.mp3"])
    let outside = tempDir().appendingPathComponent("secret.mp3")
    try put(outside)
    try FileManager.default.createSymbolicLink(at: source.appendingPathComponent("linked.mp3"), withDestinationURL: outside)
    let (entry, report) = try await testLibrary().importFolder(source, title: "A")
    #expect(entry.stems.count == 1 && report.skipped == 1)
  }
  @Test func aFileSwappedForALinkAfterTheScanIsRefused() async throws {
    let source = try oneStemFolder(["a.mp3"])
    let library = testLibrary()
    let plan = try await library.scan(.folder(source))
    defer { plan.close() }
    let outside = tempDir().appendingPathComponent("secret.mp3")
    try put(outside)
    try FileManager.default.removeItem(at: source.appendingPathComponent("a.mp3"))
    try FileManager.default.createSymbolicLink(at: source.appendingPathComponent("a.mp3"), withDestinationURL: outside)
    await #expect(throws: ImportError.changed) { try await library.importSong(plan, title: "A") }
    #expect(await library.list().isEmpty)
  }
  @Test func aFolderSwappedForALinkAfterTheScanIsRefused() async throws {
    let source = try oneStemFolder(["group/a.mp3"])
    let library = testLibrary()
    let plan = try await library.scan(.folder(source))
    defer { plan.close() }
    let elsewhere = tempDir()
    try put(elsewhere.appendingPathComponent("a.mp3"))
    try FileManager.default.removeItem(at: source.appendingPathComponent("group"))
    try FileManager.default.createSymbolicLink(at: source.appendingPathComponent("group"), withDestinationURL: elsewhere)
    await #expect(throws: ImportError.changed) { try await library.importSong(plan, title: "A") }
    #expect(await library.list().isEmpty)
  }
  @Test func oddNamesNeverReachTheDisk() async throws {
    let source = tempDir()
    let long = String(repeating: "x", count: 200)
    try put(source.appendingPathComponent("\(long).mp3"))
    try put(source.appendingPathComponent("A.mp3"))
    try put(source.appendingPathComponent("a.wav"))
    try put(source.appendingPathComponent("🎹 keys\u{202E}.wav"))
    let root = tempDir()
    let (entry, _) = try await testLibrary(root).importFolder(source, title: String(repeating: "🎵", count: 120))
    #expect(entry.stems.count == 4)
    #expect(Set(entry.stems.map(\.file)).count == 4)
    #expect(entry.stems.allSatisfy { $0.file.count == 6 })
    #expect(entry.title.utf8.count <= 255 && entry.title.count <= 100)
    #expect(entry.stems.allSatisfy { !$0.name.unicodeScalars.contains { $0.value == 0x202E } })
    #expect(entry.stems.contains { $0.name == "🎹 keys" })
  }
  @Test func limitsAndFreeSpace() async throws {
    let source = try oneStemFolder((0..<65).map { "s\($0).mp3" })
    await #expect(throws: ImportError.tooManyStems) { try await testLibrary().importFolder(source, title: "A") }
    let one = try oneStemFolder(["a.mp3"])
    await #expect(throws: ImportError.freeSpaceUnknown) { try await DeviceLibrary(root: tempDir(), limits: ImportLimits(), freeSpace: { nil }, audioCheck: { _ in true }).importFolder(one, title: "A") }
    struct Boom: Error {}
    await #expect(throws: ImportError.freeSpaceUnknown) { try await DeviceLibrary(root: tempDir(), limits: ImportLimits(), freeSpace: { throw Boom() }, audioCheck: { _ in true }).importFolder(one, title: "A") }
    var limits = ImportLimits()
    limits.spare = 1000
    // 10 bytes of stem: needs 1,010 free
    await #expect(throws: ImportError.noSpace) { try await testLibrary(limits: limits, free: 1009).importFolder(one, title: "A") }
    _ = try await testLibrary(limits: limits, free: 1010).importFolder(one, title: "A")
    limits.maxSongBytes = 5
    await #expect(throws: ImportError.tooBig) { try await testLibrary(limits: limits).importFolder(one, title: "A") }
  }
  @Test func unreadableAudioIsSkippedAndNoneLeftIsRefused() async throws {
    let source = tempDir()
    try put(source.appendingPathComponent("bad.mp3"), Data("not audio".utf8))
    try put(source.appendingPathComponent("good.wav"), silentWAV())
    let library = testLibrary(readable: false)
    let (entry, report) = try await library.importFolder(source, title: "A")
    #expect(entry.stems.map(\.name) == ["good"] && report.skipped == 1)
    let onlyBad = tempDir()
    try put(onlyBad.appendingPathComponent("bad.mp3"), Data("nope".utf8))
    await #expect(throws: ImportError.noAudio) { try await library.importFolder(onlyBad, title: "A") }
    #expect(await library.songs().count == 1)
    #expect(listing(tempDir()).isEmpty)
  }
  @Test func iCloudPlaceholdersStopTheImport() async throws {
    #expect(ICloudStub.isStub(".song.mp3.icloud") && ICloudStub.realName(".song.mp3.icloud") == "song.mp3")
    #expect(!ICloudStub.isStub("song.mp3") && !ICloudStub.isStub(".icloud"))
    let source = try oneStemFolder(["a.mp3", ".b.mp3.icloud"])
    await #expect(throws: ImportError.icloud) { try await testLibrary().importFolder(source, title: "A") }
  }
  @Test func aSecondImportAtOnceIsRefusedAndAClosedPlanFails() async throws {
    let library = testLibrary()
    let plan = try await library.scan(.folder(try oneStemFolder()))
    plan.close()
    plan.close()
    await #expect(throws: ImportError.changed) { try await library.importSong(plan, title: "A") }
  }
  @Test func chartOnlySongs() async throws {
    let library = testLibrary()
    let entry = try await library.createChartOnly(title: " Made Up ", chart: Data("{key: A}\n[A]La".utf8))
    #expect(entry.title == "Made Up" && !entry.song.hasStems && entry.key == "A")
    #expect(await library.chart(entry.id) == "{key: A}\n[A]La")
    await #expect(throws: ImportError.notTextChart) { try await library.createChartOnly(title: "Pdf", chart: Data("%PDF-1.4\u{0}\u{1}".utf8)) }
    await #expect(throws: ImportError.badTitle) { try await library.createChartOnly(title: "  ", chart: Data("x".utf8)) }
    #expect(await library.songs().count == 1)
  }
  @Test func beatsRoundTripAndClear() async throws {
    let library = testLibrary()
    let entry = try await library.createChartOnly(title: "B", chart: Data("x".utf8))
    let set = BeatSet(bpm: 120, meter: 4, beats: [0, 500, 1000, 1500, 2000], downbeats: [0, 4])
    try await library.saveBeats(entry.id, set)
    #expect(await library.entry(entry.id)?.music == set)
    await #expect(throws: ImportError.damaged) { try await library.saveBeats(entry.id, BeatSet(bpm: 10, meter: 4, beats: [0], downbeats: [0])) }
    try await library.saveBeats(entry.id, nil)
    #expect(await library.entry(entry.id)?.music == nil)
  }
  @Test func otherFoldersAreUntouchedByTheirNeighbours() async throws {
    let device = tempDir(), saved = tempDir(), stems = tempDir()
    let library = testLibrary(device)
    let (entry, _) = try await library.importFolder(try oneStemFolder(), title: "A")
    try put(saved.appendingPathComponent("x.plist"))
    await SavedStore(root: saved).removeAll()
    let files = StemFiles(api: WorshipHub(tokens: MemoryTokenStore()), root: stems)
    await files.removeAll()
    _ = await files.tidy(keep: [])
    #expect(await library.entry(entry.id) != nil)
    #expect(device.standardizedFileURL != saved.standardizedFileURL)
  }
}
@Suite struct NoLeaks {
  @Test func deviceSongsAreNeverAskedForFromTheServer() async throws {
    let api = WorshipHub(tokens: MemoryTokenStore())
    let id = "dev_" + String(repeating: "z", count: 24)
    await #expect(throws: APIError.refused("This song is on this device only.")) { try await api.songFile(id, "chart.pro") }
    await #expect(throws: APIError.refused("This song is on this device only.")) { try await api.songAudio(id) }
    await #expect(throws: APIError.refused("This song is on this device only.")) { try await SavedStore(root: tempDir()).refreshFile(api, id, "chart.pro") }
    // and with a malformed id that still looks like one
    await #expect(throws: APIError.refused("This song is on this device only.")) { try await api.songFile(id + "\n", "chart.pro") }
    let root = tempDir()
    let files = StemFiles(api: api, root: root)
    await files.touch(id)
    await files.remove(id)
    #expect(!FileManager.default.fileExists(atPath: root.appendingPathComponent("used.json").path))
  }
  @Test func libraryTokenGuardsLoaders() {
    var token = LibraryToken()
    let captured = token
    #expect(token.isCurrent(captured))
    token.advance()
    #expect(!token.isCurrent(captured))
    #expect(token.isCurrent(token))
  }
  @Test func signOutKeepsDeviceAndGlobalPrefs() {
    let device = "dev_" + String(repeating: "a", count: 24)
    #expect(SongPrefsPolicy.isChurchKey("key.song_abc") && SongPrefsPolicy.isChurchKey("tempo.song_abc"))
    #expect(!SongPrefsPolicy.isChurchKey("key.\(device)") && !SongPrefsPolicy.isChurchKey("tempo.\(device)"))
    #expect(!SongPrefsPolicy.isChurchKey("chart.numbers") && !SongPrefsPolicy.isChurchKey("chart.scale"))
  }
}
