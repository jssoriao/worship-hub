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
  private func song(_ id: String, bytes: Int, in root: URL) throws {
    let folder = root.appendingPathComponent(id).appendingPathComponent("standard", isDirectory: true)
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    try Data(count: bytes).write(to: folder.appendingPathComponent("bass.mp3"))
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
      #expect(error.message == "You're offline.")
    }
  }
}
