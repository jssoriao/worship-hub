import Foundation
import Testing
@testable import WorshipHubKit

private func tempFolder() -> URL {
  FileManager.default.temporaryDirectory.appendingPathComponent("wh-test-\(UUID().uuidString)", isDirectory: true)
}

@Suite struct Saved {
  @Test func keepsAnswersWithTheirETag() async throws {
    let store = SavedStore(root: tempFolder())
    #expect(await store.entry("songs") == nil)
    await store.save([Song(id: "song_a", title: "A", artist: nil, key: "G", bpm: 72, meter: 4, hasStems: true)], for: "songs")
    #expect(await store.value([Song].self, "songs")?.first?.title == "A")
    await store.save(Data("[G]La".utf8), etag: "\"abc\"", for: "song_a/chart.pro")
    #expect(await store.entry("song_a/chart.pro")?.etag == "\"abc\"")
    await store.removeAll()
    #expect(await store.entry("songs") == nil)
  }

  @Test func asksWithTheSavedETag() async throws {
    let server = FakeServer { request in
      request.headerFields[.init("If-None-Match")!] == "\"abc\"" ? (304, "", [:]) : (200, "{}", ["ETag": "\"abc\""])
    }
    let api = WorshipHub(baseURL: URL(string: "https://x.test")!, tokens: MemoryTokenStore("t"), transport: server, fetchFile: { try await server.fetch($0) })
    guard case .fresh(_, let etag) = try await api.songFile("song_a", "chart.pro") else { Issue.record("not fresh"); return }
    #expect(etag == "\"abc\"")
    guard case .notModified = try await api.songFile("song_a", "chart.pro", etag: etag) else { Issue.record("not 304"); return }
  }
}

@Suite struct StemStorage {
  private func song(_ id: String, bytes: Int, in root: URL, file: String = "bass.mp3", fill: UInt8 = 0) throws {
    let folder = root.appendingPathComponent(id).appendingPathComponent("standard", isDirectory: true)
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    try Data(repeating: fill, count: bytes).write(to: folder.appendingPathComponent(file))
  }

  @Test func reportsEachSongAndTidiesIdleThenLeastPlayed() async throws {
    let root = tempFolder()
    let files = StemFiles(api: WorshipHub(tokens: MemoryTokenStore()), root: root)
    for id in ["old", "kept", "a", "b", "c"] { try song(id, bytes: 100, in: root) }
    let now = Date()
    await files.touch("old", at: now.addingTimeInterval(-6 * 86_400))
    await files.touch("kept", at: now.addingTimeInterval(-9 * 86_400))
    await files.touch("a", at: now.addingTimeInterval(-3))
    await files.touch("b", at: now.addingTimeInterval(-2))
    await files.touch("c", at: now.addingTimeInterval(-1))
    let report = await files.report()
    #expect(report.map(\.songId) == ["c", "b", "a", "old", "kept"])
    #expect(report[0].bytes == 100 && report[0].files == 1 && report[0].tiers == ["standard"])
    // idle "old" goes; then over 300 bytes (kept songs count too) the least recently played ("a") goes; "kept" stays
    let removed = await files.tidy(keep: ["kept"], now: now, limit: 300)
    #expect(removed == ["old", "a"])
    #expect(await files.report().map(\.songId) == ["c", "b", "kept"])
  }

  @Test func aStemTwoSongsShareIsOnThePhoneOnce() async throws {
    let root = tempFolder()
    let files = StemFiles(api: WorshipHub(tokens: MemoryTokenStore()), root: root)
    // the same song saved by two churches, before stems were linked: two copies
    try song("church1", bytes: 100, in: root, file: "a1b2-bass.mp3")
    try song("church2", bytes: 100, in: root, file: "a1b2-bass.mp3")
    #expect(await files.report().reduce(0) { $0 + $1.bytes } == 200)
    #expect(await files.dedupe() == 100)
    #expect(await files.total() == 100)
    // both songs still have their stem; removing one leaves the other's file
    #expect(await files.report().map(\.bytes) == [100, 100])
    await files.remove("church1")
    #expect(await files.report().map(\.songId) == ["church2"])
    #expect(await files.total() == 100)
    // nothing left to join the second time
    #expect(await files.dedupe() == 0)
  }

  @Test func differentFilesWithTheSameNameAreLeftAlone() async throws {
    let root = tempFolder()
    let files = StemFiles(api: WorshipHub(tokens: MemoryTokenStore()), root: root)
    try song("a", bytes: 100, in: root, file: "bass.mp3", fill: 0)
    try song("b", bytes: 100, in: root, file: "bass.mp3", fill: 7)
    try song("c", bytes: 50, in: root, file: "bass.mp3", fill: 0)
    #expect(await files.dedupe() == 0)
    #expect(await files.total() == 250)
  }

  @Test func aStemAnotherSongHasIsLinkedNotDownloaded() async throws {
    let root = tempFolder()
    let files = StemFiles(api: WorshipHub(tokens: MemoryTokenStore()), root: root)
    try song("church1", bytes: 100, in: root, file: "a1b2-bass.mp3")
    let target = root.appendingPathComponent("church2/standard/a1b2-bass.mp3")
    #expect(await files.linkTwin(at: target))
    #expect(FileManager.default.fileExists(atPath: target.path))
    #expect(await files.total() == 100)
    // another fingerprint is another file: nothing to link
    #expect(await files.linkTwin(at: root.appendingPathComponent("church2/standard/ffff-bass.mp3")) == false)
    // another quality is another file too
    #expect(await files.linkTwin(at: root.appendingPathComponent("church2/saver/a1b2-bass.mp3")) == false)
  }

  @Test func tidyCountsASharedStemOnce() async throws {
    let root = tempFolder()
    let files = StemFiles(api: WorshipHub(tokens: MemoryTokenStore()), root: root)
    try song("a", bytes: 100, in: root, file: "a1b2-bass.mp3")
    try song("b", bytes: 100, in: root, file: "a1b2-bass.mp3")
    await files.dedupe()
    let now = Date()
    await files.touch("a", at: now.addingTimeInterval(-2))
    await files.touch("b", at: now.addingTimeInterval(-1))
    // 100 bytes on the phone, so a 100-byte limit removes nothing (two copies would have removed "a")
    #expect(await files.tidy(keep: [], now: now, limit: 100).isEmpty)
    // over the limit: the least played goes, the shared file stays for the other song
    #expect(await files.tidy(keep: [], now: now, limit: 50) == ["a", "b"])
  }

  @Test func aSongNeverPlayedCountsFromItsDownload() async throws {
    let root = tempFolder()
    let files = StemFiles(api: WorshipHub(tokens: MemoryTokenStore()), root: root)
    try song("fresh", bytes: 10, in: root)
    #expect(await files.tidy(keep: []).isEmpty)
    #expect(await files.tidy(keep: [], now: Date().addingTimeInterval(6 * 86_400)) == ["fresh"])
  }
}

@Suite struct SavedFiles {
  @Test func listsEachSongsFiles() async throws {
    let store = SavedStore(root: tempFolder())
    await store.save(Data("abc".utf8), etag: nil, for: SavedStore.fileKey("song_a", "chart.pro"))
    await store.save(Data("{}".utf8), etag: nil, for: SavedStore.fileKey("song_a", "stems/manifest.json"))
    await store.save(["x"], for: "org_a/songs")
    let files = await store.songFiles()
    #expect(files.keys.sorted() == ["song_a"])
    #expect(files["song_a"]?.map(\.path).sorted() == ["chart.pro", "stems/manifest.json"])
    #expect(files["song_a"]?.first { $0.path == "chart.pro" }?.bytes == 3)
    await store.removeFiles(of: "song_a")
    #expect(await store.songFiles().isEmpty)
  }
}

@Suite struct OfflineErrors {
  @Test func aMissingServerIsOfflineAlsoThroughTheClient() async throws {
    let api = WorshipHub(baseURL: URL(string: "http://127.0.0.1:9")!, tokens: MemoryTokenStore("t"))
    do {
      _ = try await api.songs()
      Issue.record("answered")
    } catch {
      #expect(error.isOffline)
      #expect(error.message == "Not saved yet. Connect once to open it.")
    }
  }
}
@Suite struct SavedTitles {
  private func song(_ id: String, _ title: String) -> Song {
    Song(id: id, title: title)
  }
  @Test func namesSongsOfEveryChurchKept() async throws {
    let store = SavedStore(root: tempFolder())
    await store.save([song("song_a", "One")], for: SavedKey.songs(church: "org_a"))
    await store.save([song("song_b", "Two")], for: SavedKey.songs(church: "org_b"))
    await store.save(Data("x".utf8), for: SavedStore.fileKey("song_a", "chart.pro"))
    let titles = await store.savedSongTitles()
    #expect(titles == ["song_a": "One", "song_b": "Two"])
  }
  @Test func aSharedSongNamesBothChurches() async throws {
    let store = SavedStore(root: tempFolder())
    await store.save([song("song_a", "One")], for: SavedKey.songs(church: "org_a"))
    await store.save([song("song_a", "One"), song("song_b", "Two")], for: SavedKey.songs(church: "org_b"))
    let found = await store.savedSongChurches()
    #expect(found["song_a"]?.sorted() == ["org_a", "org_b"])
    #expect(found["song_b"] == ["org_b"])
  }
  @Test func aRemovedChurchTitlesGo() async throws {
    let store = SavedStore(root: tempFolder())
    await store.save([song("song_a", "One")], for: SavedKey.songs(church: "org_a"))
    await store.removeChurch("org_a")
    #expect(await store.savedSongTitles().isEmpty)
  }
  @Test func anEmptySavedListIsStillASavedCopy() async throws {
    let store = SavedStore(root: tempFolder())
    await store.save([ServiceSummary](), for: "org_a/services")
    #expect(await store.entry("org_a/services") != nil)
    #expect(await store.value([ServiceSummary].self, "org_a/services")?.isEmpty == true)
  }
}
@Suite struct SavedProtection {
  @Test func theSavedFolderIsOutOfBackups() async throws {
    let root = tempFolder()
    let store = SavedStore(root: root)
    await store.save("x", for: "org_a/songs")
    let values = try root.resourceValues(forKeys: [.isExcludedFromBackupKey])
    #expect(values.isExcludedFromBackup == true)
  }
}
@Suite struct PrefetchAfterSwitch {
  private func api() -> WorshipHub {
    let server = FakeServer { _ in (404, "", [:]) }
    return WorshipHub(baseURL: URL(string: "https://x.test")!, tokens: MemoryTokenStore("t"), transport: server, fetchFile: { try await server.fetch($0) })
  }
  @Test func aMissingAnswerRemovesTheFileOnlyWhileTheLibraryHolds() async throws {
    let store = SavedStore(root: tempFolder())
    await store.save(Data("[G]La".utf8), etag: "\"a\"", for: SavedStore.fileKey("song_a", "chart.pro"))
    // the library changed: nothing is requested, nothing is removed
    await #expect(throws: CancellationError.self) { try await store.refreshFile(api(), "song_a", "chart.pro", holds: { false }) }
    #expect(await store.entry(SavedStore.fileKey("song_a", "chart.pro")) != nil)
    // it changed while the request was out: still nothing removed
    let flips = Flips()
    await #expect(throws: CancellationError.self) { try await store.refreshFile(api(), "song_a", "chart.pro", holds: { await flips.next() }) }
    #expect(await store.entry(SavedStore.fileKey("song_a", "chart.pro")) != nil)
    // still the same library: the server's "no such file" removes it
    _ = try await store.refreshFile(api(), "song_a", "chart.pro", holds: { true })
    #expect(await store.entry(SavedStore.fileKey("song_a", "chart.pro")) == nil)
  }
}
private actor Flips {
  var calls = 0
  func next() -> Bool { calls += 1; return calls == 1 }
}
@Suite struct ReturnToActiveChurch {
  @Test func activeChurchWithNothingSavedIsRefusedOffline() {
    #expect(OfflineSwitch.returnRefusal(churchName: "B", hasSavedSongs: false, offline: true) == "Nothing saved for B yet. Connect once to open it.")
    #expect(OfflineSwitch.returnRefusal(churchName: "B", hasSavedSongs: true, offline: true) == nil)
    #expect(OfflineSwitch.returnRefusal(churchName: "B", hasSavedSongs: false, offline: false) == nil)
  }
}
