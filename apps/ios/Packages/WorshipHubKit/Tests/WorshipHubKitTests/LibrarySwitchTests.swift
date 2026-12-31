import Foundation
import Testing
@testable import WorshipHubKit
@Suite struct LibrarySwitching {
  @Test func switchingAsksOnlyWhenTheOpenSongDoesNotBelongToTheDestination() {
    // nothing open: never asks
    #expect(!SwitchPolicy.needsPrompt(open: nil, destination: .device))
    #expect(!SwitchPolicy.needsPrompt(open: nil, destination: nil))
    // a church song is open
    #expect(SwitchPolicy.needsPrompt(open: .church("org_a"), destination: .device))
    #expect(SwitchPolicy.needsPrompt(open: .church("org_a"), destination: .church("org_b")))
    #expect(!SwitchPolicy.needsPrompt(open: .church("org_a"), destination: .church("org_a")))
    // a device song is open
    #expect(SwitchPolicy.needsPrompt(open: .device, destination: .church("org_a")))
    #expect(!SwitchPolicy.needsPrompt(open: .device, destination: .device))
    // signing in closes an open device song, so it asks
    #expect(SwitchPolicy.needsPrompt(open: .device, destination: nil))
  }
  /// A loader that captured church A, then the person switched to B before the answer came back.
  private func deliver(_ scope: ChurchScope, name: String, value: [String], currentChurch: String?, token: LibraryToken, into store: SavedStore) async {
    if scope.holds(church: currentChurch, token: token) { await store.save(value, for: scope.key(name)) }
  }
  @Test func aSlowAnswerFromChurchAIsNeverSavedUnderChurchB() async {
    let store = SavedStore(root: tempDir())
    var token = LibraryToken()
    let scopeA = ChurchScope(church: "org_a", token: token)
    // the person switches to church B while A's request is in flight
    token.advance()
    await deliver(scopeA, name: "songs", value: ["A song"], currentChurch: "org_b", token: token, into: store)
    #expect(await store.value([String].self, "org_b/songs") == nil)
    #expect(await store.value([String].self, "org_a/songs") == nil)
  }
  @Test func aSlowChurchAnswerIsDroppedAfterSwitchingToTheDevice() async {
    let store = SavedStore(root: tempDir())
    var token = LibraryToken()
    let scope = ChurchScope(church: "org_a", token: token)
    token.advance()  // the device library was chosen
    await deliver(scope, name: "services", value: ["x"], currentChurch: "org_a", token: token, into: store)
    #expect(await store.value([String].self, "org_a/services") == nil)
  }
  @Test func anAnswerForTheChurchStillShownIsSavedUnderItsOwnKey() async {
    let store = SavedStore(root: tempDir())
    let token = LibraryToken()
    let scope = ChurchScope(church: "org_a", token: token)
    await deliver(scope, name: "songs", value: ["A song"], currentChurch: "org_a", token: token, into: store)
    #expect(await store.value([String].self, "org_a/songs") == ["A song"])
    #expect(scope.key("songs") == "org_a/songs")
    // same church but a newer generation (switched away and back): old answer dropped
    var later = token
    later.advance()
    #expect(!scope.holds(church: "org_a", token: later))
  }
}
@Suite struct PartlyRestoredSongs {
  @Test func aSongMissingAStemHasNoAudioAndIsFlagged() async throws {
    let source = tempDir()
    try put(source.appendingPathComponent("bass.wav"))
    try put(source.appendingPathComponent("keys.wav"))
    let root = tempDir()
    let library = testLibrary(root)
    let (entry, _) = try await library.importFolder(source, title: "A")
    #expect(await library.audio(entry.id)?.stems.count == 2)
    let first = try #require(entry.stems.first)
    try FileManager.default.removeItem(at: root.appendingPathComponent(entry.id).appendingPathComponent("stems/\(first.file)"))
    #expect(await library.audio(entry.id) == nil)
    let after = try #require(await library.entry(entry.id))
    #expect(after.stemsMissing && !after.song.hasStems)
  }
}
@Suite struct ImportsWhileOthersRead {
  /// Holds the copy loop after its first chunk until the test lets go.
  private final class Gate: @unchecked Sendable {
    let reached = DispatchSemaphore(value: 0)
    let release = DispatchSemaphore(value: 0)
    private let lock = NSLock()
    private var tripped = false
    func waitUntilCopying() { reached.wait() }
    func hit() {
      lock.lock()
      let first = !tripped
      tripped = true
      lock.unlock()
      if first {
        reached.signal()
        release.wait()
      }
    }
  }
  @Test func listSweepAndASecondImportMidCopyLeaveTheFirstAlone() async throws {
    let source = tempDir()
    try put(source.appendingPathComponent("a.wav"), Data(count: 3_000_000))
    try put(source.appendingPathComponent("b.wav"), Data(count: 1_000))
    let root = tempDir()
    let library = testLibrary(root)
    let plan = try await library.scan(.folder(source))
    let other = try await library.scan(.folder(try { let s = tempDir(); try put(s.appendingPathComponent("c.wav")); return s }()))
    let gate = Gate()
    let running = Task { try await library.importSong(plan, title: "First") { _, _ in gate.hit() } }
    await Task.detached { gate.waitUntilCopying() }.value
    // mid-copy: not listed, not swept, a second import is refused
    #expect(await library.songs().isEmpty)
    #expect(await library.list().isEmpty)
    await library.sweep(now: Date().addingTimeInterval(86_400))
    let staged = (try? FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent(".staging").path)) ?? []
    #expect(staged.count == 1)
    await #expect(throws: ImportError.busy) { try await library.importSong(other, title: "Second") }
    gate.release.signal()
    let (entry, _) = try await running.value
    #expect(entry.stems.count == 2)
    #expect(await library.songs().map(\.id) == [entry.id])
    #expect(await library.audio(entry.id)?.stems.count == 2)
    #expect(((try? FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent(".staging").path)) ?? []).isEmpty)
  }
  @Test func cancellingMidCopyLeavesNoSong() async throws {
    let source = tempDir()
    try put(source.appendingPathComponent("a.wav"), Data(count: 3_000_000))
    let root = tempDir()
    let library = testLibrary(root)
    let plan = try await library.scan(.folder(source))
    let gate = Gate()
    let running = Task { try await library.importSong(plan, title: "First") { _, _ in gate.hit() } }
    await Task.detached { gate.waitUntilCopying() }.value
    running.cancel()
    gate.release.signal()
    _ = try? await running.value
    #expect(await library.songs().isEmpty)
    #expect(((try? FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent(".staging").path)) ?? []).isEmpty)
  }
}
@Suite @MainActor struct ReturningToTheActiveChurch {
  /// A -> B (blocked on the network) -> device -> A: B must finish before A's job runs, and B must write nothing.
  @Test func aChoiceOfTheCurrentChurchRunsAfterAnOvertakenSwitchAndOnlyItWrites() async {
    let queue = ChoiceQueue()
    var token = LibraryToken()
    var log: [String] = []
    var gate: CheckedContinuation<Void, Never>?
    token.advance()
    let bToken = token
    let b = Task { @MainActor in
      await queue.run(captured: bToken, current: { token }) {
        log.append("B starts")
        await withCheckedContinuation { gate = $0 }
        log.append("B ends")
      }
    }
    while gate == nil { await Task.yield() }
    token.advance()  // On This Device
    token.advance()  // back to A (cancels the pending B)
    let aToken = token
    let a = Task { @MainActor in
      await queue.run(captured: aToken, current: { token }) { log.append("A shows") }
    }
    await Task.yield()
    #expect(log == ["B starts"])  // A waits for B's activation to finish
    gate?.resume()
    await b.value
    await a.value
    #expect(log == ["B starts", "B ends", "A shows"])
  }
  @Test func aSwitchStillWaitingWritesNothingOnceTheCurrentChurchIsChosen() async {
    let queue = ChoiceQueue()
    var token = LibraryToken()
    var log: [String] = []
    var gate: CheckedContinuation<Void, Never>?
    let first = Task { @MainActor in
      let t = token
      await queue.run(captured: t, current: { token }) { await withCheckedContinuation { gate = $0 } }
    }
    while gate == nil { await Task.yield() }
    token.advance()
    let c = token
    let second = Task { @MainActor in await queue.run(captured: c, current: { token }) { log.append("current church") } }
    token.advance()  // a third choice before the second gets its turn
    let c3 = token
    let third = Task { @MainActor in await queue.run(captured: c3, current: { token }) { log.append("third") } }
    gate?.resume()
    await first.value; await second.value; await third.value
    #expect(log == ["third"])
  }
}
@Suite @MainActor struct ChoicesCountedWhenAsked {
  /// Each choice takes its token at once (as `requestSwitch` does); tasks may then start in any order and only the newest writes.
  @Test func onlyTheNewestChoiceWritesWhateverOrderTheTasksStart() async {
    let queue = ChoiceQueue()
    var token = LibraryToken()
    var log: [String] = []
    token.advance()
    let first = token  // church B
    token.advance()
    let second = token  // On This Device, asked a moment later
    // the later choice's task happens to be created first
    let b = Task { @MainActor in await queue.run(captured: second, current: { token }) { log.append("device") } }
    let a = Task { @MainActor in await queue.run(captured: first, current: { token }) { log.append("church B") } }
    await a.value
    await b.value
    #expect(log == ["device"])
  }
  @Test func offlineActionsSayYoureOffline() {
    #expect(URLError(.notConnectedToInternet).actionMessage == "You're offline.")
    #expect(URLError(.notConnectedToInternet).message == "Not saved yet. Connect once to open it.")
  }
}
