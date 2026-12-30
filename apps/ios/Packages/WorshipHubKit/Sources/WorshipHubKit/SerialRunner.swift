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
