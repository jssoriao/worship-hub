import Foundation

/// What this device remembers per song, so the chart and Practice agree: the key it is played in (semitones from the
/// recording) and the tempo. And for every chart: Numbers or Letters, and the text size.
enum SongPrefs {
  private static var store: UserDefaults { .standard }

  static func key(_ songId: String) -> Int { store.integer(forKey: "key.\(songId)") }

  static func setKey(_ semitones: Int, for songId: String) {
    semitones == 0 ? store.removeObject(forKey: "key.\(songId)") : store.set(semitones, forKey: "key.\(songId)")
  }

  static func tempo(_ songId: String) -> Double {
    let rate = store.double(forKey: "tempo.\(songId)")
    return rate > 0 ? rate : 1
  }

  static func setTempo(_ rate: Double, for songId: String) {
    abs(rate - 1) < 1e-6 ? store.removeObject(forKey: "tempo.\(songId)") : store.set(rate, forKey: "tempo.\(songId)")
  }

  static var numbers: Bool {
    get { store.bool(forKey: "chart.numbers") }
    set { store.set(newValue, forKey: "chart.numbers") }
  }

  /// charts scroll to the section being played (on unless turned off)
  static var follow: Bool {
    get { store.object(forKey: "chart.follow") as? Bool ?? true }
    set { store.set(newValue, forKey: "chart.follow") }
  }

  /// text size of charts, 1 = normal
  static var scale: Double {
    get { store.object(forKey: "chart.scale") as? Double ?? 1 }
    set { store.set(newValue, forKey: "chart.scale") }
  }

  /// Everything, gone (sign-out).
  static func forget() {
    for name in store.dictionaryRepresentation().keys where name.hasPrefix("key.") || name.hasPrefix("tempo.") || name.hasPrefix("chart.") {
      store.removeObject(forKey: name)
    }
  }
}
