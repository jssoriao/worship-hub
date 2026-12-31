import Foundation
import Testing
@testable import WorshipHubKit
private let oldChart = "[C]Old made-up line"
private let newChart = "{key: A}\n[A]New made-up line"
private func stems() throws -> URL {
  let source = tempDir()
  try put(source.appendingPathComponent("a.mp3"))
  return source
}
private func leftovers(_ root: URL, _ id: String) -> [String] {
  let names = (try? FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent(id).path)) ?? []
  return names.filter { ["chart.op", "chart.pro.tmp", "chart.pro.trash"].contains($0) }
}
@Suite struct ChartJournalTests {
  /// A song with the old chart, then an operation that "crashes" at `step`; a new library on the same folder (the next launch) reads it.
  private func crash(at step: DeviceLibrary.ChartStep, remove: Bool) async throws -> (DeviceLibrary, URL, String) {
    let root = tempDir("lib")
    let library = testLibrary(root)
    let (entry, _) = try await library.importFolder(try stems(), title: "T")
    try await library.importChart(entry.id, Data(oldChart.utf8))
    await library.setFaults { if $0 == step { throw DeviceLibrary.SimulatedCrash() } }
    if remove { _ = try? await library.removeChart(entry.id) } else { _ = try? await library.importChart(entry.id, Data(newChart.utf8)) }
    return (testLibrary(root), root, entry.id)
  }
  @Test func replaceCrashAtEveryBoundaryLeavesTheOldOrTheNewChartWithItsKey() async throws {
    let steps: [DeviceLibrary.ChartStep] = [.replaceTempWritten, .replaceMarkerWritten, .replaceRenamed, .replaceMetadataSaved]
    for step in steps {
      let (next, root, id) = try await crash(at: step, remove: false)
      let text = try #require(await next.chart(id), "\(step)")
      let key = await next.entry(id)?.key
      if step == .replaceTempWritten {
        #expect(text == oldChart && key == nil, "\(step)")
      } else {
        #expect(text == newChart && key == "A", "\(step)")
      }
      #expect(leftovers(root, id).isEmpty, "\(step)")
      #expect(await next.entry(id)?.hasChart == true)
    }
  }
  @Test func removeCrashAtEveryBoundaryLeavesTheChartOrNone() async throws {
    let steps: [DeviceLibrary.ChartStep] = [.removeMarkerWritten, .removeRenamed, .removeTrashDeleted]
    for step in steps {
      let (next, root, id) = try await crash(at: step, remove: true)
      // the marker decided the removal: it is finished, never half done
      #expect(await next.chart(id) == nil, "\(step)")
      #expect(await next.entry(id)?.hasChart == false, "\(step)")
      #expect(leftovers(root, id).isEmpty, "\(step)")
    }
  }
  @Test func aFailureThatIsNotACrashStillEndsConsistent() async throws {
    struct Failure: Error {}
    final class Once: @unchecked Sendable { var done = false }
    for step in [DeviceLibrary.ChartStep.replaceTempWritten, .replaceMarkerWritten, .replaceRenamed, .replaceMetadataSaved] {
      let root = tempDir("lib")
      let library = testLibrary(root)
      let (entry, _) = try await library.importFolder(try stems(), title: "T")
      try await library.importChart(entry.id, Data(oldChart.utf8))
      let once = Once()
      await library.setFaults { if $0 == step, !once.done { once.done = true; throw Failure() } }
      let outcome = try? await library.importChart(entry.id, Data(newChart.utf8))
      let text = try #require(await library.chart(entry.id))
      let key = await library.entry(entry.id)?.key
      // reported as done only when it is done, and the key always agrees with the chart
      if outcome != nil { #expect(step != .replaceTempWritten && step != .replaceMarkerWritten, "\(step)") }
      if outcome != nil { #expect(text == newChart && key == "A", "\(step)") }
      else { #expect(text == oldChart && key == nil, "\(step)") }
      #expect(leftovers(root, entry.id).isEmpty, "\(step)")
    }
  }
  @Test func strayTempFilesAreDiscardedAndTheOnlyChartIsKept() async throws {
    let root = tempDir("lib")
    let library = testLibrary(root)
    let (entry, _) = try await library.importFolder(try stems(), title: "T")
    try await library.importChart(entry.id, Data(oldChart.utf8))
    let folder = root.appendingPathComponent(entry.id)
    try Data("half".utf8).write(to: folder.appendingPathComponent("chart.pro.tmp"))
    try Data("junk".utf8).write(to: folder.appendingPathComponent("chart.pro.trash"))
    try Data("not json".utf8).write(to: folder.appendingPathComponent("chart.op"))
    let next = testLibrary(root)
    #expect(await next.chart(entry.id) == oldChart)
    #expect(leftovers(root, entry.id).isEmpty)
    // a trashed chart with no live one and no marker comes back
    try FileManager.default.moveItem(at: folder.appendingPathComponent("chart.pro"), to: folder.appendingPathComponent("chart.pro.trash"))
    #expect(await testLibrary(root).chart(entry.id) == oldChart)
  }
  @Test func anUnreadableTempFileNeverReplacesTheChart() async throws {
    let root = tempDir("lib")
    let library = testLibrary(root)
    let (entry, _) = try await library.importFolder(try stems(), title: "T")
    try await library.importChart(entry.id, Data(oldChart.utf8))
    let folder = root.appendingPathComponent(entry.id)
    try Data("{\"op\":\"replace\"}".utf8).write(to: folder.appendingPathComponent("chart.op"))
    try Data([0, 1, 2, 0xff]).write(to: folder.appendingPathComponent("chart.pro.tmp"))
    #expect(await testLibrary(root).chart(entry.id) == oldChart)
    #expect(leftovers(root, entry.id).isEmpty)
  }
}
