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
  /// A choice is counted when it is made (as the app does at the tap), before its task runs.
  func claim() -> LibraryToken {
    token.advance()
    return token
  }
  /// choices that stay in progress until the test lets them finish (no timing: the order never depends on the machine's load)
  var held: Set<String> = []
  func ask(_ name: String, hold: Bool = false, captured: LibraryToken) async {
    if hold { held.insert(name) }
    await queue.run(captured: captured, current: { self.token }) {
      self.log.events.append("\(name) start")
      while self.held.contains(name) { await Task.yield() }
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
    let tb = sim.claim()
    let b = Task { @MainActor in await sim.ask("B", hold: true, captured: tb) }
    await started("B start", sim.log)
    let tc = sim.claim()
    let c = Task { @MainActor in await sim.ask("C", captured: tc) }
    // "On This Device": advanced at once, applied at once
    sim.token.advance()
    sim.screen = "device"
    sim.held.remove("B")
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
    let tb = sim.claim()
    let b = Task { @MainActor in await sim.ask("B", hold: true, captured: tb) }
    await started("B start", sim.log)
    let tc = sim.claim()
    let c = Task { @MainActor in await sim.ask("C", captured: tc) }
    sim.held.remove("B")
    await b.value
    await c.value
    #expect(sim.log.events == ["B start", "C start", "C wrote"])
    #expect(sim.screen == "C")
  }
}

/// Waits (without a fixed sleep) until the log shows `event`, so the order never depends on how busy the machine is.
@MainActor
private func started(_ event: String, _ log: Log) async {
  while !log.events.contains(event) { await Task.yield() }
}
