import Foundation
/// Runs jobs one after another, in the order they were asked for: a church switch that starts later never overtakes an earlier
/// one, so the server's active church and the library on screen end on the same, newest choice.
@MainActor
public final class SerialRunner {
  private var tail: Task<Void, Never>?
  public init() {}
  public func run(_ work: @escaping @MainActor () async -> Void) async {
    let previous = tail
    let job = Task { @MainActor in
      await previous?.value
      await work()
    }
    tail = job
    await job.value
  }
}
/// Library choices (a church, this device, signing in or out) in one order. Each choice advances a `LibraryToken` when it is asked
/// for; a job runs in turn, but only if no newer choice has been made since, so a church switch still waiting (or still on the
/// network) can never override a later "On This Device" or a later church.
@MainActor
public final class ChoiceQueue {
  private let runner = SerialRunner()
  public init() {}
  /// `captured` is the token taken when the choice was made; `current` reads the token as it is now.
  public func run(captured: LibraryToken, current: @escaping @MainActor () -> LibraryToken, _ work: @escaping @MainActor () async -> Void) async {
    await runner.run {
      guard current().isCurrent(captured) else { return }
      await work()
    }
  }
}
