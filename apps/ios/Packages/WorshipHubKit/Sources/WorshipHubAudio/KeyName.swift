/// Key names moved by semitones: "E" + 3 = "G", "F#m" - 1 = "Fm". Flat keys stay flat, sharp keys sharp.
public enum KeyName {
  private static let sharps = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]
  private static let flats = ["C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B"]
  /// keys usually written with flats
  private static let flatKeys: Set<String> = ["F", "Bb", "Eb", "Ab", "Db", "Gb", "Dm", "Gm", "Cm", "Fm", "Bbm", "Ebm"]

  public static func shift(_ key: String, by semitones: Int) -> String {
    guard semitones != 0, let match = key.firstMatch(of: /^([A-G])([#b]?)(.*)$/) else { return key }
    let root = String(match.1) + String(match.2)
    let rest = String(match.3)
    guard let index = sharps.firstIndex(of: root) ?? flats.firstIndex(of: root) else { return key }
    let moved = ((index + semitones) % 12 + 12) % 12
    let useFlats = match.2 == "b" || (match.2.isEmpty && flatKeys.contains(root + rest))
    return (useFlats ? flats : sharps)[moved] + rest
  }
}
