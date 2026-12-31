import Foundation
/// The one rule for chart text that came from outside: a picked file, pasted text, a file in a folder or a zip.
public enum ChartFileText {
  public static let maxBytes = 512 * 1024
  /// Extensions taken automatically from a folder or zip.
  public static let autoExtensions: Set<String> = ["pro", "cho", "chordpro", "crd"]
  /// Extensions a person may pick by hand.
  public static let pickedExtensions: Set<String> = ["pro", "cho", "chordpro", "crd", "txt"]
  /// Bytes to text: caps the bytes before decoding, refuses NUL bytes, decodes UTF-8, else UTF-16 with a BOM, else Latin-1;
  /// control and format characters (except newline, tab, return) are removed; the result is capped and never empty.
  public static func validate(_ data: Data, maxBytes: Int = ChartFileText.maxBytes) throws -> String {
    guard data.count <= maxBytes else { throw ImportError.notTextChart }
    let bytes = [UInt8](data)
    var text: String
    if bytes.starts(with: [0xFF, 0xFE]) || bytes.starts(with: [0xFE, 0xFF]) {
      guard let decoded = String(data: data, encoding: .utf16) else { throw ImportError.notTextChart }
      text = decoded
    } else {
      if bytes.contains(0) { throw ImportError.notTextChart }
      text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) ?? ""
    }
    if text.unicodeScalars.contains(where: { $0 == "\0" }) { throw ImportError.notTextChart }
    var cleaned = String.UnicodeScalarView()
    for scalar in text.unicodeScalars {
      if scalar == "\n" || scalar == "\t" || scalar == "\r" { cleaned.append(scalar); continue }
      switch scalar.properties.generalCategory {
      case .control, .format: continue
      default: cleaned.append(scalar)
      }
    }
    let result = String(cleaned)
    guard result.utf8.count <= maxBytes, !result.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw ImportError.notTextChart }
    return result
  }
  public static func isChartFile(_ name: String, picked: Bool = false) -> Bool {
    let ext = (name as NSString).pathExtension.lowercased()
    return (picked ? pickedExtensions : autoExtensions).contains(ext)
  }
  /// The `{key: X}` of an imported chart, for the song's key.
  public static func key(of text: String) -> String? {
    guard let match = text.firstMatch(of: /\{\s*key\s*:\s*([A-G][#b]?m?)\s*\}/.ignoresCase()) else { return nil }
    return String(match.1)
  }
}
/// What this device remembers per song that is a church's (a sign-out forgets those), and what is not.
public enum SongPrefsPolicy {
  /// `key.<songId>` and `tempo.<songId>` of a church song. Device songs and the global chart settings stay.
  public static func isChurchKey(_ name: String) -> Bool {
    for prefix in ["key.", "tempo."] where name.hasPrefix(prefix) {
      let id = String(name.dropFirst(prefix.count))
      return !DeviceID.looksLikeDevice(id)
    }
    return false
  }
}
/// Where an incoming zip may be imported from, and what may be deleted afterwards.
public struct OpenInDecision: Sendable, Equatable {
  public let source: URL
  /// the exact file to delete after the import (only a copy the system or the app made for us), else nil
  public let cleanup: URL?
}
public enum OpenInPolicy {
  public static func evaluate(_ url: URL, inboxRoot: URL, incomingRoot: URL) -> OpenInDecision? {
    guard url.isFileURL, url.pathExtension.lowercased() == "zip" else { return nil }
    var info = stat()
    // the link itself, not what it points at
    guard lstat(url.path, &info) == 0, (info.st_mode & S_IFMT) == S_IFREG else { return nil }
    let canonical = url.resolvingSymlinksInPath().standardizedFileURL
    var target = stat()
    guard stat(canonical.path, &target) == 0, (target.st_mode & S_IFMT) == S_IFREG else { return nil }
    let inside = [inboxRoot, incomingRoot].contains { isDescendant(canonical, of: $0.resolvingSymlinksInPath().standardizedFileURL) }
    return OpenInDecision(source: canonical, cleanup: inside ? canonical : nil)
  }
  static func isDescendant(_ url: URL, of root: URL) -> Bool {
    let a = url.pathComponents, b = root.pathComponents
    return a.count > b.count && Array(a.prefix(b.count)) == b
  }
}
