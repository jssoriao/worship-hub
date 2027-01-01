import Foundation
import Darwin
/// Where a song's files come from.
public enum ImportSource: Sendable {
  /// a folder of stems (a subfolder is a group)
  case folder(URL)
  /// a zip file
  case zip(URL)
  /// audio files picked one by one
  case files([URL])
}
/// What a scan found in a folder, zip or pick: nothing is copied yet. Holds the folder or zip open (one descriptor chain)
/// until `close()` (also on deinit), so what is imported is what was scanned or the import fails cleanly.
public final class ImportPlan: @unchecked Sendable {
  public struct Item: Sendable, Hashable {
    /// where it is in the source (folder or zip path components); a picked file has one component
    let path: [String]
    let index: Int
    public let name: String
    public let group: String
    public let size: Int64
    public let ext: String
    /// the base name of the file, for deciding a group's combined stem
    let stem: String
  }
  public let stems: [Item]
  /// a chart found beside the stems
  public let chart: Item?
  /// a beat file found beside the stems (top level or a `stems` folder) that reads as a beat grid, and what it gave
  public private(set) var beatFile: Item?
  public private(set) var beatPreview: BeatFileResult?
  /// a chords file found the same way, the key file beside it (for the spelling), and what the chords file gave
  public private(set) var chordsFile: Item?
  public private(set) var keyFile: Item?
  public private(set) var chordsPreview: ChordsFileResult?
  public let totalBytes: Int64
  public let skipped: Int
  public private(set) var warnings: [String]
  public let suggestedTitle: String
  /// "12 stems in 3 groups, 842 MB"
  public var summary: String {
    let groups = Set(stems.map(\.group).filter { !$0.isEmpty }).count
    var text = "\(stems.count) stem\(stems.count == 1 ? "" : "s")"
    if groups > 0 { text += " in \(groups) group\(groups == 1 ? "" : "s")" }
    text += ", \(ByteCountFormatter.string(fromByteCount: totalBytes, countStyle: .file))"
    if chart != nil { text += " · chart" }
    if beatPreview != nil { text += " · beat" }
    if chordsPreview != nil { text += " · chords" }
    return text
  }
  enum Backing {
    case folder(Int32)
    case zip(ZipArchive, [Int: ZipArchive.Entry])
    case files([Int: (fd: Int32, size: Int64)])
  }
  let backing: Backing
  private let lock = NSLock()
  private var closed = false
  init(backing: Backing, stems: [Item], chart: Item?, totalBytes: Int64, skipped: Int, warnings: [String], suggestedTitle: String) {
    self.backing = backing
    self.stems = stems
    self.chart = chart
    self.totalBytes = totalBytes
    self.skipped = skipped
    self.warnings = warnings
    self.suggestedTitle = suggestedTitle
  }
  /// Releases the folder, zip or files. Safe to call again.
  public func close() {
    lock.lock()
    defer { lock.unlock() }
    guard !closed else { return }
    closed = true
    switch backing {
    case .folder(let fd): Darwin.close(fd)
    case .zip(let archive, _): archive.close()
    case .files(let files): for file in files.values { Darwin.close(file.fd) }
    }
  }
  public var isClosed: Bool {
    lock.lock()
    defer { lock.unlock() }
    return closed
  }
  deinit { close() }
  // MARK: Scanning
  static func scan(_ source: ImportSource, limits: ImportLimits) throws -> ImportPlan {
    switch source {
    case .folder(let url): return try scanFolder(url, limits: limits)
    case .zip(let url): return try scanZip(url, limits: limits)
    case .files(let urls): return try scanFiles(urls, limits: limits)
    }
  }
  /// Up to 12 .json files at the top level or in `stems` are read (at most `BeatFile.maxBytes` each) and told apart by content: the first
  /// that reads as a beat grid, the first that reads as a chords file and a key file. One that is recognised but refused (a row with a mistake)
  /// is not used, and a warning says why.
  fileprivate func chooseFiles(_ candidates: [(path: [String], size: Int64, entry: Int)]) {
    let ordered = candidates.filter { $0.size <= Int64(BeatFile.maxBytes) }.sorted { a, b in
      let ra = Self.beatRank(a.path), rb = Self.beatRank(b.path)
      return ra != rb ? ra < rb : a.path.joined(separator: "/") < b.path.joined(separator: "/")
    }
    var keyData: Data?
    var chordsData: Data?
    for candidate in ordered.prefix(12) {
      let item = Item(path: candidate.path, index: candidate.entry, name: candidate.path.last ?? "", group: "", size: candidate.size, ext: "json", stem: "")
      guard let data = readSmall(item, limit: BeatFile.maxBytes) else { continue }
      if beatFile == nil {
        do {
          let result = try BeatFile.read(data, useFileDuration: false)
          beatFile = item
          beatPreview = result
          continue
        } catch BeatFileError.notABeatFile {
        } catch {
          warnings.append("\(item.name): \(Self.skipped(error))")
          continue
        }
      }
      if chordsFile == nil, ChordsFile.recognises(data) {
        chordsFile = item
        chordsData = data
      } else if keyFile == nil, ChordsFile.keyInfo(data) != nil {
        keyFile = item
        keyData = data
      }
    }
    if let chordsData {
      do {
        chordsPreview = try ChordsFile.read(chordsData, keyFile: keyData)
      } catch {
        warnings.append("\(chordsFile?.name ?? "chords.json"): \(Self.skipped(error))")
        chordsFile = nil
      }
    }
  }
  /// A refusal as an import warning: the song is still added, so not "Try another file."
  private static func skipped(_ error: Error) -> String {
    error.localizedDescription.replacingOccurrences(of: " Try another file.", with: "") + " The song was added without it."
  }
  /// top level before the stems folder, the usual names before other names
  private static func beatRank(_ path: [String]) -> Int {
    let name = (path.last ?? "").lowercased()
    return (path.count == 1 ? 0 : 10) + (BeatFile.preferredNames.firstIndex(of: name) ?? BeatFile.preferredNames.count)
  }
  /// A small file of the source read into memory, or nil (missing, changed, or over `limit` bytes).
  func readSmall(_ item: Item, limit: Int) -> Data? {
    var data = Data()
    do {
      switch backing {
      case .zip(let archive, let entries):
        guard let entry = entries[item.index], entry.uncompressed <= UInt64(limit) else { return nil }
        try archive.extract(entry) { bytes in
          guard data.count + bytes.count <= limit else { throw ImportError.tooBig }
          data.append(Data(bytes))
        }
      case .folder(let root):
        let (fd, size) = try SafeFS.openUnder(root, item.path)
        defer { Darwin.close(fd) }
        guard size >= 0, size <= Int64(limit) else { return nil }
        var buffer = [UInt8](repeating: 0, count: Int(size) + 1)
        let got = try buffer.withUnsafeMutableBytes { try SafeFS.readAt(fd, $0.baseAddress!, Int(size) + 1, 0) }
        guard got == Int(size) else { return nil }
        data = Data(buffer.prefix(got))
      case .files: return nil
      }
    } catch { return nil }
    return data
  }
  static func isAudio(_ name: String) -> Bool { DeviceLibrary.audioExtensions.contains((name as NSString).pathExtension.lowercased()) }
  private static func title(from name: String) -> String {
    DisplayName.clean(((name as NSString).deletingPathExtension).replacingOccurrences(of: "_", with: " "), fallback: "")
  }
  private static func finish(_ found: [(path: [String], group: String, size: Int64, entry: Int)], chart: (path: [String], size: Int64, entry: Int)?, skipped: Int, warnings: [String], suggested: String, limits: ImportLimits, beats: [(path: [String], size: Int64, entry: Int)] = [], backing: (_ stems: [Item]) -> Backing) throws -> ImportPlan {
    guard !found.isEmpty else { throw ImportError.noAudio }
    guard found.count <= limits.maxStems else { throw ImportError.tooManyStems }
    var total: Int64 = 0
    for item in found {
      guard item.size <= limits.maxStemBytes else { throw ImportError.tooBig }
      total += item.size
    }
    guard total <= limits.maxSongBytes else { throw ImportError.tooBig }
    let ordered = found.sorted {
      if $0.group != $1.group { return $0.group.localizedStandardCompare($1.group) == .orderedAscending }
      return ($0.path.last ?? "").localizedStandardCompare($1.path.last ?? "") == .orderedAscending
    }
    var items: [Item] = []
    var number = 0
    for entry in ordered {
      number += 1
      let file = entry.path.last ?? ""
      let base = (file as NSString).deletingPathExtension
      items.append(Item(path: entry.path, index: entry.entry, name: DisplayName.clean(base.replacingOccurrences(of: "_", with: " "), fallback: "Stem \(number)"), group: entry.group, size: entry.size, ext: (file as NSString).pathExtension.lowercased(), stem: DisplayName.clean(base)))
    }
    let chartItem = chart.map { Item(path: $0.path, index: $0.entry, name: $0.path.last ?? "", group: "", size: $0.size, ext: ($0.path.last! as NSString).pathExtension.lowercased(), stem: "") }
    var notes = warnings
    let groups = Set(items.map(\.group).filter { !$0.isEmpty })
    if groups.count > 12 { notes.append("This looks like several songs.") }
    let plan = ImportPlan(backing: backing(items), stems: items, chart: chartItem, totalBytes: total, skipped: skipped, warnings: notes, suggestedTitle: suggested)
    plan.chooseFiles(beats)
    return plan
  }
  private static func scanFiles(_ urls: [URL], limits: ImportLimits) throws -> ImportPlan {
    var files: [Int: (fd: Int32, size: Int64)] = [:]
    var found: [(path: [String], group: String, size: Int64, entry: Int)] = []
    var skipped = 0
    func closeAll() { for f in files.values { Darwin.close(f.fd) } }
    do {
      for url in urls {
        let name = url.lastPathComponent
        if ICloudStub.isStub(name) { throw ImportError.icloud }
        guard isAudio(name) else { skipped += 1; continue }
        if (try? url.resourceValues(forKeys: [.ubiquitousItemDownloadingStatusKey]).ubiquitousItemDownloadingStatus).map({ $0 != .current }) == true { throw ImportError.icloud }
        let opened = try SafeFS.openFile(url.path)
        files[found.count] = opened
        found.append(([name], "", opened.size, found.count))
      }
      return try finish(found, chart: nil, skipped: skipped, warnings: [], suggested: urls.count == 1 ? title(from: urls[0].lastPathComponent) : "", limits: limits) { _ in .files(files) }
    } catch {
      closeAll()
      throw error
    }
  }
  private static func scanFolder(_ url: URL, limits: ImportLimits) throws -> ImportPlan {
    let root = try SafeFS.openRoot(url.path)
    var scanned = 0
    var skipped = 0
    var found: [(path: [String], group: String, size: Int64, entry: Int)] = []
    var charts: [(path: [String], size: Int64, entry: Int)] = []
    var beatCandidates: [(path: [String], size: Int64, entry: Int)] = []
    do {
      func walk(_ dir: Int32, _ path: [String], depth: Int) throws {
        for item in try SafeFS.list(dir) {
          scanned += 1
          if scanned > limits.maxEntries { throw ImportError.tooManyFiles }
          if ICloudStub.isStub(item.name) { throw ImportError.icloud }
          if item.name.hasPrefix(".") || item.isLink { skipped += 1; continue }
          switch item.kind {
          case .directory:
            guard depth < 8, let child = SafeFS.openDirectory(dir, item.name) else { skipped += 1; continue }
            defer { Darwin.close(child) }
            try walk(child, path + [item.name], depth: depth + 1)
          case .file:
            if isAudio(item.name) {
              found.append((path + [item.name], path.first.map { DisplayName.clean($0, fallback: "Group") } ?? "", item.size, found.count))
            } else if path.isEmpty, ChartFileText.isChartFile(item.name) {
              charts.append((path + [item.name], item.size, charts.count))
            } else if BeatFile.isCandidate(item.name), isBeatPlace(path) {
              beatCandidates.append((path + [item.name], item.size, beatCandidates.count))
            } else {
              skipped += 1
            }
          case .other: skipped += 1
          }
        }
      }
      try walk(root, [], depth: 0)
      let chart = charts.sorted { $0.path[0] < $1.path[0] }.first
      skipped += max(0, charts.count - 1)
      return try finish(found, chart: chart, skipped: skipped, warnings: [], suggested: title(from: url.lastPathComponent), limits: limits, beats: beatCandidates) { _ in .folder(root) }
    } catch {
      Darwin.close(root)
      throw error
    }
  }
  /// A beat file is taken from the top level or from a top-level folder named `stems`.
  static func isBeatPlace(_ folders: [String]) -> Bool { folders.isEmpty || (folders.count == 1 && folders[0].lowercased() == "stems") }
  /// The path components of a zip entry's name when it may be imported; nil to skip it.
  static func safeComponents(_ name: String) -> [String]? {
    guard !name.hasPrefix("/"), name.range(of: #"^[A-Za-z]:"#, options: .regularExpression) == nil else { return nil }
    var parts = name.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
    if parts.last == "" { parts.removeLast() }
    guard !parts.isEmpty else { return nil }
    for part in parts {
      if part.isEmpty || part == "." || part == ".." || part.hasPrefix(".") || part == "__MACOSX" || part.utf8.count > 255 { return nil }
      for scalar in part.unicodeScalars {
        switch scalar.properties.generalCategory {
        case .control, .format: return nil
        default: break
        }
      }
    }
    return parts
  }
  private static func scanZip(_ url: URL, limits: ImportLimits) throws -> ImportPlan {
    let archive = try ZipArchive.open(path: url.path, maxEntries: limits.maxEntries, maxBytes: limits.maxZipBytes)
    do {
      var skipped = 0
      var kept: [(parts: [String], entry: ZipArchive.Entry, index: Int)] = []
      var seen = Set<String>()
      for (index, entry) in archive.entries.enumerated() {
        guard !entry.isDirectory, !entry.isSymlink, let parts = safeComponents(entry.name) else { if !entry.isDirectory { skipped += 1 }; continue }
        let file = parts.last!
        guard isAudio(file) || ChartFileText.isChartFile(file) || BeatFile.isCandidate(file) else { skipped += 1; continue }
        let key = parts.joined(separator: "/").folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
        guard seen.insert(key).inserted else { skipped += 1; continue }
        kept.append((parts, entry, index))
      }
      // a single wrapper folder is stripped; the first folder level that is left is the group
      var wrapper: String?
      if let first = kept.first?.parts.first, kept.allSatisfy({ $0.parts.count >= 2 && $0.parts[0] == first }) {
        wrapper = first
        kept = kept.map { ($0.parts.dropFirst().map { $0 }, $0.entry, $0.index) }
      }
      var found: [(path: [String], group: String, size: Int64, entry: Int)] = []
      var charts: [(path: [String], size: Int64, entry: Int)] = []
      var beatCandidates: [(path: [String], size: Int64, entry: Int)] = []
      var entries: [Int: ZipArchive.Entry] = [:]
      for item in kept {
        let file = item.parts.last!
        entries[item.index] = item.entry
        if isAudio(file) {
          found.append((item.parts, item.parts.count > 1 ? DisplayName.clean(item.parts[0], fallback: "Group") : "", Int64(clamping: item.entry.uncompressed), item.index))
        } else if BeatFile.isCandidate(file) {
          if isBeatPlace(Array(item.parts.dropLast())) { beatCandidates.append((item.parts, Int64(clamping: item.entry.uncompressed), item.index)) } else { skipped += 1 }
        } else if item.parts.count == 1 {
          charts.append((item.parts, Int64(clamping: item.entry.uncompressed), item.index))
        } else {
          skipped += 1
        }
      }
      let named = wrapper.flatMap { w in charts.first { ($0.path[0] as NSString).deletingPathExtension.caseInsensitiveCompare(w) == .orderedSame } }
      let chart = named ?? charts.sorted { $0.path[0] < $1.path[0] }.first
      skipped += max(0, charts.count - 1)
      var warnings: [String] = []
      if found.count > limits.maxStems { warnings.append("This looks like several songs.") }
      let plan = try finish(found, chart: chart, skipped: skipped, warnings: warnings, suggested: title(from: url.lastPathComponent), limits: limits, beats: beatCandidates) { _ in .zip(archive, entries) }
      return plan
    } catch {
      archive.close()
      throw error
    }
  }
}
