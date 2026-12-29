import Foundation
import Testing
@testable import WorshipHubKit

private func temp() -> URL {
  FileManager.default.temporaryDirectory.appendingPathComponent("wh-device-\(UUID().uuidString)", isDirectory: true)
}

private func touch(_ url: URL, bytes: Int = 10) throws {
  try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
  try Data(count: bytes).write(to: url)
}

@Suite struct DeviceSongs {
  @Test func importsAFolderWithGroupsAsOneSong() async throws {
    let source = temp()
    try touch(source.appendingPathComponent("bass.mp3"))
    try touch(source.appendingPathComponent("lead_vocals.wav"))
    try touch(source.appendingPathComponent("guitar/guitar.mp3"))
    try touch(source.appendingPathComponent("guitar/acoustic_guitar.mp3"))
    try touch(source.appendingPathComponent("guitar/electric_guitar.m4a"))
    try touch(source.appendingPathComponent("notes.txt"))
    let library = DeviceLibrary(root: temp())
    let entry = try await library.importFolder(source, title: "  Morning Song ")
    #expect(entry.id.hasPrefix("dev_") && entry.id.count == 28)
    #expect(entry.title == "Morning Song")
    #expect(entry.song.isOnDevice && entry.song.hasStems)
    #expect(entry.stems.count == 5)
    let guitar = try #require(entry.stems.first { $0.file == "guitar/guitar.mp3" })
    #expect(guitar.mix && guitar.group == "guitar")
    #expect(entry.stems.filter(\.mix).count == 1)
    let audio = try #require(await library.audio(entry.id))
    // band order: vocals, bass, then the guitar group (combined first)
    #expect(audio.stems.map(\.name) == ["lead vocals", "bass", "guitar", "acoustic guitar", "electric guitar"])
    #expect(audio.stems.allSatisfy { $0.url.isFileURL && FileManager.default.fileExists(atPath: $0.url.path) })
    #expect(await library.list().map(\.id) == [entry.id])
  }

  @Test func importsPickedFilesAndRefusesNoAudio() async throws {
    let source = temp()
    try touch(source.appendingPathComponent("Click.wav"))
    try touch(source.appendingPathComponent("Keys.mp3"))
    let library = DeviceLibrary(root: temp())
    let entry = try await library.importFiles([source.appendingPathComponent("Click.wav"), source.appendingPathComponent("Keys.mp3")], title: "")
    #expect(entry.title == "New Song")
    #expect(entry.stems.map(\.group) == ["", ""])
    await #expect(throws: DeviceLibrary.ImportError.noAudio) { try await library.importFiles([source.appendingPathComponent("x.txt")], title: "A") }
    #expect(await library.list().count == 1)
  }

  @Test func renamesKeepsAChartAndRemoves() async throws {
    let source = temp()
    try touch(source.appendingPathComponent("a.mp3"), bytes: 100)
    let library = DeviceLibrary(root: temp())
    let entry = try await library.importFolder(source, title: "A")
    try await library.rename(entry.id, to: "B")
    #expect(await library.entry(entry.id)?.title == "B")
    try await library.saveChart(entry.id, "{title: B}\n[G]La")
    #expect(await library.chart(entry.id) == "{title: B}\n[G]La")
    try await library.saveChart(entry.id, "  ")
    #expect(await library.chart(entry.id) == nil)
    #expect(await library.size(entry.id) >= 100)
    await library.remove(entry.id)
    #expect(await library.list().isEmpty)
  }
}

@Suite struct DeviceStems {
  @Test func aDeviceSongsStemsAreNeverDownloaded() async throws {
    let source = temp()
    try touch(source.appendingPathComponent("bass.mp3"))
    let library = DeviceLibrary(root: temp())
    let entry = try await library.importFolder(source, title: "A")
    let audio = try #require(await library.audio(entry.id))
    let files = StemFiles(api: WorshipHub(tokens: MemoryTokenStore()), root: temp())
    #expect(await files.has(audio.stems, in: audio))
    #expect(try await files.file(for: audio.stems[0], in: audio) == audio.stems[0].url)
  }
}
