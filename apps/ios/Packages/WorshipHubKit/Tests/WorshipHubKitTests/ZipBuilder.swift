import Foundation
import Compression
@testable import WorshipHubKit
/// Builds zips by hand for the tests (made-up content only), including damaged and hostile ones.
struct ZipBuilder {
  struct Spec {
    var name: String
    var data: Data = Data()
    var deflate = false
    var flags: UInt16 = 0
    var host: UInt8 = 3
    var external: UInt32 = 0o100644 << 16
    var centralCRC: UInt32?
    var centralUSize: UInt32?
    var centralCSize: UInt32?
    var localCRC: UInt32?
    var localUSize: UInt32?
    var localCSize: UInt32?
    var descriptor: Descriptor?
    var rawCompressed: Data?
    var centralMethod: UInt16?
    var centralFlags: UInt16?
    enum Descriptor { case signed, unsigned, none, wrong }
  }
  var specs: [Spec] = []
  var comment = Data()
  var eocdTotal: UInt16?
  var disk: UInt16 = 0
  var centralOffsetShift: Int64 = 0
  var zip64Locator = false
  var overlapSecond = false
  mutating func add(_ name: String, _ data: Data = Data(), deflate: Bool = false, _ tweak: (inout Spec) -> Void = { _ in }) {
    var spec = Spec(name: name, data: data, deflate: deflate)
    tweak(&spec)
    specs.append(spec)
  }
  static func crc(_ data: Data) -> UInt32 {
    var crc = CRC32()
    data.withUnsafeBytes { crc.update($0) }
    return crc.value
  }
  static func deflated(_ data: Data) -> Data {
    guard !data.isEmpty else { return Data() }
    let capacity = data.count + 1024
    var out = [UInt8](repeating: 0, count: capacity)
    let n = data.withUnsafeBytes { src in
      compression_encode_buffer(&out, capacity, src.bindMemory(to: UInt8.self).baseAddress!, data.count, nil, COMPRESSION_ZLIB)
    }
    return Data(out.prefix(n))
  }
  static func le16(_ v: UInt16) -> [UInt8] { [UInt8(v & 0xFF), UInt8(v >> 8)] }
  static func le32(_ v: UInt32) -> [UInt8] { [UInt8(v & 0xFF), UInt8((v >> 8) & 0xFF), UInt8((v >> 16) & 0xFF), UInt8(v >> 24)] }
  func build() -> Data {
    var out = Data()
    var central = Data()
    for spec in specs {
      let nameBytes = Data(spec.name.utf8)
      let compressed = spec.rawCompressed ?? (spec.deflate ? Self.deflated(spec.data) : spec.data)
      let crc = Self.crc(spec.data)
      let method: UInt16 = spec.deflate ? 8 : 0
      let offset = UInt32(out.count)
      let bit3 = spec.flags & 0x8 != 0
      var local = Data([0x50, 0x4B, 3, 4])
      local += Self.le16(20) + Self.le16(spec.flags) + Self.le16(method) + Self.le16(0) + Self.le16(0x21)
      local += Self.le32(spec.localCRC ?? (bit3 ? 0 : crc))
      local += Self.le32(spec.localCSize ?? (bit3 ? 0 : UInt32(compressed.count)))
      local += Self.le32(spec.localUSize ?? (bit3 ? 0 : UInt32(spec.data.count)))
      local += Self.le16(UInt16(nameBytes.count)) + Self.le16(0) + nameBytes
      out += local + compressed
      if bit3 {
        switch spec.descriptor ?? .unsigned {
        case .signed: out += Data([0x50, 0x4B, 7, 8]) + Data(Self.le32(crc) + Self.le32(UInt32(compressed.count)) + Self.le32(UInt32(spec.data.count)))
        case .unsigned: out += Data(Self.le32(crc) + Self.le32(UInt32(compressed.count)) + Self.le32(UInt32(spec.data.count)))
        case .wrong: out += Data(Self.le32(crc ^ 1) + Self.le32(UInt32(compressed.count)) + Self.le32(UInt32(spec.data.count)))
        case .none: break
        }
      }
      var entry = Data([0x50, 0x4B, 1, 2])
      entry += Self.le16(UInt16(spec.host) << 8 | 20) + Self.le16(20) + Self.le16(spec.centralFlags ?? spec.flags) + Self.le16(spec.centralMethod ?? method) + Self.le16(0) + Self.le16(0x21)
      entry += Self.le32(spec.centralCRC ?? crc) + Self.le32(spec.centralCSize ?? UInt32(compressed.count)) + Self.le32(spec.centralUSize ?? UInt32(spec.data.count))
      entry += Self.le16(UInt16(nameBytes.count)) + Self.le16(0) + Self.le16(0) + Self.le16(0) + Self.le16(0)
      entry += Self.le32(spec.external) + Self.le32(overlapSecond && !central.isEmpty ? 0 : offset) + nameBytes
      central += entry
    }
    let cdOffset = UInt32(Int64(out.count) + centralOffsetShift)
    out += central
    if zip64Locator { out += Data([0x50, 0x4B, 6, 7]) + Data(count: 16) }
    var eocd = Data([0x50, 0x4B, 5, 6])
    eocd += Self.le16(disk) + Self.le16(0) + Self.le16(eocdTotal ?? UInt16(specs.count)) + Self.le16(eocdTotal ?? UInt16(specs.count))
    eocd += Self.le32(UInt32(central.count)) + Self.le32(cdOffset) + Self.le16(UInt16(comment.count)) + comment
    return out + eocd
  }
  func write(to directory: URL, as name: String = "song.zip") throws -> URL {
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    let url = directory.appendingPathComponent(name)
    try build().write(to: url)
    return url
  }
}
/// A small valid WAV (silence), made up.
func silentWAV(frames: Int = 4410, rate: Int = 44100) -> Data {
  var d = Data("RIFF".utf8)
  func le32(_ v: Int) -> Data { Data(ZipBuilder.le32(UInt32(v))) }
  func le16(_ v: Int) -> Data { Data(ZipBuilder.le16(UInt16(v))) }
  d += le32(36 + frames * 2) + Data("WAVEfmt ".utf8) + le32(16) + le16(1) + le16(1) + le32(rate) + le32(rate * 2) + le16(2) + le16(16)
  d += Data("data".utf8) + le32(frames * 2) + Data(count: frames * 2)
  return d
}
func tempDir(_ label: String = "wh") -> URL {
  FileManager.default.temporaryDirectory.appendingPathComponent("\(label)-\(UUID().uuidString)", isDirectory: true)
}
/// A library for tests: tiny caps, plenty of free space, and every file counts as readable audio (made-up bytes).
func testLibrary(_ root: URL = tempDir("lib"), limits: ImportLimits? = nil, free: Int64? = 10_000_000_000, readable: Bool = true) -> DeviceLibrary {
  var l = limits ?? ImportLimits()
  if limits == nil { l.spare = 0 }
  let check: (@Sendable (URL) -> Bool)? = readable ? { @Sendable _ in true } : nil
  return DeviceLibrary(root: root, limits: l, freeSpace: { free }, audioCheck: check)
}
func put(_ url: URL, _ data: Data = Data(count: 10)) throws {
  try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
  try data.write(to: url)
}
/// every file and folder under `url` (relative paths), for "nothing was created outside"
func listing(_ url: URL) -> [String] {
  let base = url.resolvingSymlinksInPath().path
  let e = FileManager.default.enumerator(atPath: url.path)
  return (e?.allObjects as? [String] ?? []).sorted().map { base + "/" + $0 }
}
