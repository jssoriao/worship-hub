import Foundation
import Testing
@testable import WorshipHubKit
@Suite struct ChartEditSaveTests {
  private func song() async throws -> (DeviceLibrary, String) {
    let source = tempDir()
    try put(source.appendingPathComponent("a.mp3"))
    let library = testLibrary()
    let (entry, _) = try await library.importFolder(source, title: "T")
    return (library, entry.id)
  }
  @Test func editorTextReadsBackAndSetsTheKey() async throws {
    let (library, id) = try await song()
    let text = "{key: D}\n[D]Made up [G]words"
    try await library.importChart(id, Data(text.utf8))
    #expect(await library.chart(id) == text)
    #expect(await library.entry(id)?.key == "D")
  }
  @Test func plainTextIsStored() async throws {
    let (library, id) = try await song()
    try await library.importChart(id, Data("Just some made up words".utf8))
    #expect(await library.chart(id) == "Just some made up words")
  }
  @Test func blankAndTooLongAreRefusedAndKeepTheOldChart() async throws {
    let (library, id) = try await song()
    try await library.importChart(id, Data("[C]Old".utf8))
    await #expect(throws: ImportError.notTextChart) { try await library.importChart(id, Data("  \n ".utf8)) }
    await #expect(throws: ImportError.notTextChart) { try await library.importChart(id, Data(String(repeating: "a", count: ChartFileText.maxBytes + 1).utf8)) }
    #expect(await library.chart(id) == "[C]Old")
  }
  @Test func aCrashBeforeTheRenameKeepsTheOldChart() async throws {
    let (library, id) = try await song()
    try await library.importChart(id, Data("[C]Old".utf8))
    await library.setFaults { if $0 == .replaceTempWritten { throw DeviceLibrary.SimulatedCrash() } }
    _ = try? await library.importChart(id, Data("[C]New".utf8))
    #expect(await library.chart(id) == "[C]Old")
  }
}
