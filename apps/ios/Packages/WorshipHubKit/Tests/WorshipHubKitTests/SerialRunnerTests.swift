import Testing
@testable import WorshipHubKit

@MainActor
final class Log { var events: [String] = [] }

@MainActor
final class Sim {
  let queue = ChoiceQueue()
  let log = Log()
  var token = LibraryToken()
  var screen = "start"
  func ask(_ name: String, delay: Int) async {
    token.advance()
    let captured = token
    await queue.run(captured: captured, current: { self.token }) {
      self.log.events.append("\(name) start")
      try? await Task.sleep(for: .milliseconds(delay))
      guard self.token.isCurrent(captured) else { return }
      self.screen = name
      self.log.events.append("\(name) wrote")
    }
  }
}
@Suite("Serial runner")
struct SerialAndDraftTests {
  @Test("overlapping switches run in order and the newest ends last")
  @MainActor
  func serial() async {
    let runner = SerialRunner()
    let log = Log()
    async let first: Void = runner.run {
      log.events.append("B start")
      try? await Task.sleep(for: .milliseconds(80))
      log.events.append("B end")
    }
    try? await Task.sleep(for: .milliseconds(10))
    async let second: Void = runner.run {
      log.events.append("C start")
      log.events.append("C end")
    }
    _ = await (first, second)
    #expect(log.events == ["B start", "B end", "C start", "C end"])
  }

  @Test("church B, church C, then the device: only the device is shown and nothing of B or C is written")
  @MainActor
  func deviceAfterQueuedChurches() async {
    let sim = Sim()
    let b = Task { @MainActor in await sim.ask("B", delay: 80) }
    try? await Task.sleep(for: .milliseconds(10))
    let c = Task { @MainActor in await sim.ask("C", delay: 10) }
    try? await Task.sleep(for: .milliseconds(10))
    // "On This Device": advanced at once, applied at once
    sim.token.advance()
    sim.screen = "device"
    await b.value
    await c.value
    #expect(sim.screen == "device")
    #expect(!sim.log.events.contains("B wrote"))
    #expect(!sim.log.events.contains("C wrote"))
    // C never even started: it was overtaken while it waited behind B
    #expect(!sim.log.events.contains("C start"))
  }
  @Test("a newer church choice skips an older one that has not started")
  @MainActor
  func newestChurchWins() async {
    let sim = Sim()
    let b = Task { @MainActor in await sim.ask("B", delay: 60) }
    try? await Task.sleep(for: .milliseconds(10))
    let c = Task { @MainActor in await sim.ask("C", delay: 5) }
    await b.value
    await c.value
    #expect(sim.log.events == ["B start", "C start", "C wrote"])
    #expect(sim.screen == "C")
  }
}
