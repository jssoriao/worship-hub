import Foundation

/// Songs that live on this device only (no account, outside every church; see docs/native-apps.md, "Where songs come
/// from"): stems the person imported, and later their chart and beats. Kept in Application Support, which the system does
/// not clear, one folder per song (`<id>/song.json`, `<id>/stems/...`, `<id>/chart.pro`). Never uploaded.
public actor DeviceLibrary {
  /// What is kept about a device song besides its files.
  public struct Entry: Codable, Sendable, Hashable {
    public var id: String
    public var title: String
    public var artist: String?
    public var key: String?
    public var bpm: Double?
    public var meter: Int?
    public var addedAt: Date
    /// the stems, in the order they were found (shown in band order)
    public var stems: [Stem]

    public struct Stem: Codable, Sendable, Hashable {
      /// path inside the song's `stems/` folder
      public var file: String
      public var name: String
      public var group: String
      public var mix: Bool
    }

    public var song: Song { Song(id: id, title: title, artist: artist, key: key, bpm: bpm, meter: meter, hasStems: !stems.isEmpty) }
  }

  public enum ImportError: Error, LocalizedError, Equatable {
    case noAudio
    public var errorDescription: String? { "No audio files there (WAV, MP3, M4A)." }
  }

  /// The audio the importer takes.
  public static let audioExtensions: Set<String> = ["wav", "mp3", "m4a", "aac", "aif", "aiff", "caf", "flac"]
  public static let idPrefix = "dev_"

  private let root: URL

  public init(root: URL? = nil) {
    self.root = root ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("device-library", isDirectory: true)
  }

  private func folder(_ id: String) -> URL { root.appendingPathComponent(id, isDirectory: true) }

  /// Every device song, newest first.
  public func list() -> [Entry] {
    let fm = FileManager.default
    let folders = (try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []
    return folders.compactMap { entry($0.lastPathComponent) }.sorted { $0.addedAt > $1.addedAt }
  }

  public func entry(_ id: String) -> Entry? {
    guard let data = try? Data(contentsOf: folder(id).appendingPathComponent("song.json")) else { return nil }
    return try? JSONDecoder().decode(Entry.self, from: data)
  }

  private func write(_ entry: Entry) throws {
    try FileManager.default.createDirectory(at: folder(entry.id), withIntermediateDirectories: true)
    try JSONEncoder().encode(entry).write(to: folder(entry.id).appendingPathComponent("song.json"), options: .atomic)
  }

  /// Imports a folder of stems as one song: audio at the top are single stems; a subfolder is a group (its combined stem
  /// is the file named like the folder, `guitar/guitar.mp3`, the rest its parts), as in a published song's folder.
  public func importFolder(_ source: URL, title: String) throws -> Entry {
    let fm = FileManager.default
    var found: [(source: URL, file: String, group: String)] = []
    for item in try fm.contentsOfDirectory(at: source, includingPropertiesForKeys: [.isDirectoryKey], options: [.skipsHiddenFiles]) {
      if (try? item.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) == true {
        let inside = (try? fm.contentsOfDirectory(at: item, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles])) ?? []
        for file in inside where Self.isAudio(file) {
          found.append((file, "\(item.lastPathComponent)/\(file.lastPathComponent)", item.lastPathComponent))
        }
      } else if Self.isAudio(item) {
        found.append((item, item.lastPathComponent, ""))
      }
    }
    return try add(found, title: title)
  }

  /// Imports audio files picked one by one as one song (single stems, no groups).
  public func importFiles(_ files: [URL], title: String) throws -> Entry {
    try add(files.filter(Self.isAudio).map { ($0, $0.lastPathComponent, "") }, title: title)
  }

  private func add(_ found: [(source: URL, file: String, group: String)], title: String) throws -> Entry {
    guard !found.isEmpty else { throw ImportError.noAudio }
    let id = Self.idPrefix + Self.randomId()
    let stemsFolder = folder(id).appendingPathComponent("stems", isDirectory: true)
    let fm = FileManager.default
    do {
      var stems: [Entry.Stem] = []
      for item in found {
        let target = stemsFolder.appendingPathComponent(item.file)
        try fm.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
        try fm.copyItem(at: item.source, to: target)
        let base = (item.file as NSString).lastPathComponent
        let stem = (base as NSString).deletingPathExtension
        stems.append(Entry.Stem(file: item.file, name: WorshipHub.prettyName(base), group: item.group, mix: !item.group.isEmpty && stem.caseInsensitiveCompare(item.group) == .orderedSame))
      }
      let clean = title.trimmingCharacters(in: .whitespacesAndNewlines)
      let entry = Entry(id: id, title: clean.isEmpty ? "New Song" : clean, addedAt: Date(), stems: stems)
      try write(entry)
      return entry
    } catch {
      try? fm.removeItem(at: folder(id))
      throw error
    }
  }

  /// The song's audio as the player reads it: its stems as files on this device, in band order.
  public func audio(_ id: String) -> SongAudio? {
    guard let entry = entry(id) else { return nil }
    let stemsFolder = folder(id).appendingPathComponent("stems", isDirectory: true)
    let stems = entry.stems.map { s in
      SongStem(id: s.file, name: s.name, group: s.group, mix: s.mix, url: stemsFolder.appendingPathComponent(s.file), version: nil)
    }
    return SongAudio(songId: id, tier: nil, tiers: [], stems: stems.sorted(by: WorshipHub.bandOrder), key: entry.key, bpm: entry.bpm, meter: entry.meter, beats: [])
  }

  public func rename(_ id: String, to title: String) throws {
    guard var entry = entry(id) else { return }
    let clean = title.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !clean.isEmpty else { return }
    entry.title = clean
    try write(entry)
  }

  /// The song's chart (ChordPro), if it has one.
  public func chart(_ id: String) -> String? {
    try? String(contentsOf: folder(id).appendingPathComponent("chart.pro"), encoding: .utf8)
  }

  public func saveChart(_ id: String, _ text: String?) throws {
    let file = folder(id).appendingPathComponent("chart.pro")
    if let text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
      try text.write(to: file, atomically: true, encoding: .utf8)
    } else {
      try? FileManager.default.removeItem(at: file)
    }
  }

  /// Bytes the song takes on the device.
  public func size(_ id: String) -> Int64 {
    let files = FileManager.default.enumerator(at: folder(id), includingPropertiesForKeys: [.fileSizeKey])
    var total: Int64 = 0
    while let file = files?.nextObject() as? URL { total += Int64((try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0) }
    return total
  }

  public func remove(_ id: String) {
    guard id.hasPrefix(Self.idPrefix) else { return }
    try? FileManager.default.removeItem(at: folder(id))
  }

  static func isAudio(_ url: URL) -> Bool { audioExtensions.contains(url.pathExtension.lowercased()) }

  static func randomId() -> String {
    let alphabet = Array("0123456789abcdefghijklmnopqrstuvwxyz")
    return String((0..<24).map { _ in alphabet.randomElement()! })
  }
}

extension Song {
  /// A song of this device's library (not of a church).
  public var isOnDevice: Bool { id.hasPrefix(DeviceLibrary.idPrefix) }
}
