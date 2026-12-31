import Foundation
import Testing
@testable import WorshipHubKit
@Suite struct DeviceSongs {
  @Test func importsAFolderWithGroupsAsOneSong() async throws {
    let source = tempDir()
    try put(source.appendingPathComponent("bass.mp3"))
    try put(source.appendingPathComponent("lead_vocals.wav"))
    try put(source.appendingPathComponent("guitar/guitar.mp3"))
    try put(source.appendingPathComponent("guitar/acoustic_guitar.mp3"))
    try put(source.appendingPathComponent("guitar/electric_guitar.m4a"))
    try put(source.appendingPathComponent("notes.txt"))
    let library = testLibrary()
    let (entry, report) = try await library.importFolder(source, title: "  Morning Song ")
    #expect(DeviceID.isValid(entry.id))
    #expect(entry.title == "Morning Song")
    #expect(entry.song.isOnDevice && entry.song.hasStems)
    #expect(entry.stems.count == 5)
    #expect(report.skipped == 1)
    // names on disk are generated, never the imported names
    #expect(entry.stems.allSatisfy { $0.file.range(of: #"^\d\d\.(mp3|wav|m4a)$"#, options: .regularExpression) != nil })
    let guitar = try #require(entry.stems.first { $0.name == "guitar" })
    #expect(guitar.mix && guitar.group == "guitar")
    #expect(entry.stems.filter(\.mix).count == 1)
    let audio = try #require(await library.audio(entry.id))
    #expect(audio.stems.map(\.name) == ["lead vocals", "bass", "guitar", "acoustic guitar", "electric guitar"])
    #expect(audio.stems.allSatisfy { $0.url.isFileURL && FileManager.default.fileExists(atPath: $0.url.path) })
    #expect(await library.songs().map(\.id) == [entry.id])
  }
  @Test func importsPickedFilesAndRefusesNoAudio() async throws {
    let source = tempDir()
    try put(source.appendingPathComponent("Click.wav"))
    try put(source.appendingPathComponent("Keys.mp3"))
    let library = testLibrary()
    let (entry, _) = try await library.importFiles([source.appendingPathComponent("Click.wav"), source.appendingPathComponent("Keys.mp3")], title: "")
    #expect(entry.title == "Untitled")
    #expect(entry.stems.map(\.group) == ["", ""])
    try put(source.appendingPathComponent("x.txt"))
    await #expect(throws: ImportError.noAudio) { try await library.importFiles([source.appendingPathComponent("x.txt")], title: "A") }
    #expect(await library.songs().count == 1)
  }
  @Test func renamesKeepsAChartAndDeletes() async throws {
    let source = tempDir()
    try put(source.appendingPathComponent("a.mp3"), Data(count: 100))
    let library = testLibrary()
    let (entry, _) = try await library.importFolder(source, title: "A")
    try await library.rename(entry.id, to: "B")
    #expect(await library.entry(entry.id)?.title == "B")
    await #expect(throws: ImportError.badTitle) { try await library.rename(entry.id, to: " \u{200B} ") }
    #expect(await library.entry(entry.id)?.title == "B")
    try await library.importChart(entry.id, Data("{title: B}\n{key: G}\n[G]La".utf8))
    #expect(await library.chart(entry.id)?.contains("[G]La") == true)
    #expect(await library.entry(entry.id)?.key == "G")
    try await library.removeChart(entry.id)
    #expect(await library.chart(entry.id) == nil)
    #expect(await library.size(entry.id) >= 100)
    try await library.delete(entry.id)
    #expect(await library.list().isEmpty)
  }
}
@Suite struct DeviceStems {
  @Test func aDeviceSongsStemsAreNeverDownloaded() async throws {
    let source = tempDir()
    try put(source.appendingPathComponent("bass.mp3"))
    let library = testLibrary()
    let (entry, _) = try await library.importFolder(source, title: "A")
    let audio = try #require(await library.audio(entry.id))
    let files = StemFiles(api: WorshipHub(tokens: MemoryTokenStore()), root: tempDir())
    #expect(await files.has(audio.stems, in: audio))
    #expect(try await files.file(for: audio.stems[0], in: audio) == audio.stems[0].url)
  }
}
