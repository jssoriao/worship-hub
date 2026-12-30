import Foundation
import Compression
/// A read-only zip reader with every limit ours: central directory only, no ZIP64, no encryption, no multi-disk, checked
/// arithmetic, ranges that must not overlap, CRC-32 on every extraction. Reads through one retained descriptor with `pread`.
/// The Android app follows the same rules (docs/native-apps.md).
public final class ZipArchive: @unchecked Sendable {
  public struct Entry: Sendable {
    /// the name with backslashes as separators, NFC
    public let name: String
    public let compressed: UInt64
    public let uncompressed: UInt64
    public let crc: UInt32
    public let method: UInt16
    public let isDirectory: Bool
    public let isSymlink: Bool
    let dataOffset: UInt64
  }
  public private(set) var entries: [Entry] = []
  private let fd: Int32
  private let fileSize: UInt64
  private let maxEntries: Int
  /// takes over `fd` (closed by `close()` or deinit)
  public init(fd: Int32, size: Int64, maxEntries: Int = ImportLimits.standard.maxEntries, maxBytes: Int64 = ImportLimits.standard.maxZipBytes) throws {
    self.fd = fd
    self.fileSize = UInt64(max(size, 0))
    self.maxEntries = maxEntries
    do {
      guard size <= maxBytes else { throw ImportError.unsupportedZip }
      try read()
    } catch {
      closeFD()
      throw error
    }
  }
  public static func open(path: String, maxEntries: Int = ImportLimits.standard.maxEntries, maxBytes: Int64 = ImportLimits.standard.maxZipBytes) throws -> ZipArchive {
    let (fd, size) = try SafeFS.openFile(path)
    return try ZipArchive(fd: fd, size: size, maxEntries: maxEntries, maxBytes: maxBytes)
  }
  private var closed = false
  private func closeFD() {
    if !closed { closed = true; Darwin.close(fd) }
  }
  public func close() { closeFD() }
  deinit { closeFD() }
  // MARK: Reading the directory
  private func bytes(_ offset: UInt64, _ count: Int) throws -> [UInt8] {
    guard count >= 0, let end = Self.add(offset, UInt64(count)), end <= fileSize else { throw ImportError.damagedZip }
    var buffer = [UInt8](repeating: 0, count: count)
    let got = try buffer.withUnsafeMutableBytes { try SafeFS.readAt(fd, $0.baseAddress!, count, offset) }
    guard got == count else { throw ImportError.damagedZip }
    return buffer
  }
  static func add(_ a: UInt64, _ b: UInt64) -> UInt64? {
    let (sum, overflow) = a.addingReportingOverflow(b)
    return overflow ? nil : sum
  }
  private static func u16(_ b: [UInt8], _ i: Int) -> UInt16 { UInt16(b[i]) | UInt16(b[i + 1]) << 8 }
  private static func u32(_ b: [UInt8], _ i: Int) -> UInt32 { UInt32(u16(b, i)) | UInt32(u16(b, i + 2)) << 16 }
  private func read() throws {
    guard fileSize >= 22 else { throw ImportError.damagedZip }
    let tailSize = Int(min(fileSize, 22 + 65_535))
    let tailStart = fileSize - UInt64(tailSize)
    let tail = try bytes(tailStart, tailSize)
    // the end record is the last one whose comment ends exactly at the end of the file AND whose directory ends where it
    // starts: a fake record inside the comment does not match
    var eocd: Int?
    var i = tailSize - 22
    while i >= 0 {
      if tail[i] == 0x50, tail[i + 1] == 0x4B, tail[i + 2] == 5, tail[i + 3] == 6, i + 22 + Int(Self.u16(tail, i + 20)) == tailSize {
        let at = tailStart + UInt64(i)
        let size = UInt64(Self.u32(tail, i + 12)), offset = UInt64(Self.u32(tail, i + 16))
        let sentinel = Self.u16(tail, i + 10) == 0xFFFF || size == 0xFFFF_FFFF || offset == 0xFFFF_FFFF
        let located = Self.add(offset, size).map { $0 == at || $0 + 20 == at } ?? false
        if sentinel || located {
          eocd = i
          break
        }
      }
      i -= 1
    }
    guard let at = eocd else { throw ImportError.damagedZip }
    let eocdOffset = tailStart + UInt64(at)
    let disk = Self.u16(tail, at + 4), cdDisk = Self.u16(tail, at + 6)
    let onDisk = Self.u16(tail, at + 8), total = Self.u16(tail, at + 10)
    let cdSize = Self.u32(tail, at + 12), cdOffset = Self.u32(tail, at + 16)
    if total == 0xFFFF || cdSize == 0xFFFF_FFFF || cdOffset == 0xFFFF_FFFF { throw ImportError.unsupportedZip }
    if eocdOffset >= 20 {
      let locator = try bytes(eocdOffset - 20, 4)
      if locator == [0x50, 0x4B, 6, 7] { throw ImportError.unsupportedZip }
    }
    guard disk == 0, cdDisk == 0, onDisk == total else { throw ImportError.unsupportedZip }
    guard Int(total) <= maxEntries else { throw ImportError.tooManyFiles }
    guard let cdEnd = Self.add(UInt64(cdOffset), UInt64(cdSize)), cdEnd <= eocdOffset, cdSize <= 32 * 1024 * 1024 else { throw ImportError.damagedZip }
    let directory = try bytes(UInt64(cdOffset), Int(cdSize))
    var position = 0
    var found: [Entry] = []
    var ranges: [(UInt64, UInt64)] = []
    for _ in 0..<Int(total) {
      guard position + 46 <= directory.count, Self.u32(directory, position) == 0x0201_4B50 else { throw ImportError.damagedZip }
      let made = Self.u16(directory, position + 4)
      let flags = Self.u16(directory, position + 8)
      let method = Self.u16(directory, position + 10)
      let crc = Self.u32(directory, position + 16)
      let csize = Self.u32(directory, position + 20), usize = Self.u32(directory, position + 24)
      let nameLength = Int(Self.u16(directory, position + 28)), extraLength = Int(Self.u16(directory, position + 30)), commentLength = Int(Self.u16(directory, position + 32))
      let external = Self.u32(directory, position + 38)
      let local = Self.u32(directory, position + 42)
      let next = position + 46 + nameLength + extraLength + commentLength
      guard next <= directory.count else { throw ImportError.damagedZip }
      if csize == 0xFFFF_FFFF || usize == 0xFFFF_FFFF || local == 0xFFFF_FFFF { throw ImportError.unsupportedZip }
      if flags & 0x1 != 0 || flags & 0x40 != 0 { throw ImportError.password }
      if flags & 0x2000 != 0 { throw ImportError.unsupportedZip }
      guard method == 0 || method == 8 else { throw ImportError.unsupportedZip }
      if method == 0 && csize != usize { throw ImportError.damagedZip }
      let rawName = Array(directory[(position + 46)..<(position + 46 + nameLength)])
      let name = try Self.decode(rawName, utf8Flag: flags & 0x800 != 0)
      // local header: signature, the same flags and method, bounded lengths, the data range inside the file
      let header = try bytes(UInt64(local), 30)
      guard Self.u32(header, 0) == 0x0403_4B50, Self.u16(header, 6) == flags, Self.u16(header, 8) == method else { throw ImportError.damagedZip }
      let localName = Int(Self.u16(header, 26)), localExtra = Int(Self.u16(header, 28))
      guard let dataStart = Self.add(UInt64(local), UInt64(30 + localName + localExtra)), let dataEnd = Self.add(dataStart, UInt64(csize)) else { throw ImportError.damagedZip }
      let lcrc = Self.u32(header, 14), lcsize = Self.u32(header, 18), lusize = Self.u32(header, 22)
      var rangeEnd = dataEnd
      if flags & 0x8 == 0 {
        guard lcrc == crc, lcsize == csize, lusize == usize else { throw ImportError.damagedZip }
      } else {
        for (local, central) in [(lcrc, crc), (lcsize, csize), (lusize, usize)] where local != 0 && local != central { throw ImportError.damagedZip }
        // a data descriptor: 12 bytes, with an optional 4-byte signature in front
        var descriptor = try bytes(dataEnd, 4)
        var size = 12
        if Self.u32(descriptor, 0) == 0x0807_4B50 { size = 16 }
        descriptor = try bytes(dataEnd, size)
        let base = size - 12
        guard Self.u32(descriptor, base) == crc, Self.u32(descriptor, base + 4) == csize, Self.u32(descriptor, base + 8) == usize else { throw ImportError.damagedZip }
        guard let end = Self.add(dataEnd, UInt64(size)) else { throw ImportError.damagedZip }
        rangeEnd = end
      }
      guard rangeEnd <= UInt64(cdOffset) else { throw ImportError.damagedZip }
      ranges.append((UInt64(local), rangeEnd))
      let host = made >> 8
      let mode = (external >> 16) & 0xF000
      found.append(Entry(
        name: name.replacingOccurrences(of: "\\", with: "/").precomposedStringWithCanonicalMapping,
        compressed: UInt64(csize), uncompressed: UInt64(usize), crc: crc, method: method,
        isDirectory: name.hasSuffix("/") || name.hasSuffix("\\"), isSymlink: host == 3 && mode == 0xA000, dataOffset: dataStart
      ))
      position = next
    }
    guard position == directory.count else { throw ImportError.damagedZip }
    ranges.sort { $0.0 < $1.0 }
    for (a, b) in zip(ranges, ranges.dropFirst()) where b.0 < a.1 { throw ImportError.damagedZip }
    entries = found
  }
  private static func decode(_ raw: [UInt8], utf8Flag: Bool) throws -> String {
    if !raw.contains(0), let text = String(validating: raw, as: UTF8.self) { return text }
    if utf8Flag { throw ImportError.damagedZip }
    let cp437 = CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.dosLatinUS.rawValue))
    guard let text = String(data: Data(raw), encoding: String.Encoding(rawValue: cp437)) else { throw ImportError.damagedZip }
    return text
  }
  // MARK: Extracting
  /// Passes the entry's bytes to `sink` in chunks: stored as they are, deflated through `compression_stream`. Counts what
  /// it writes, stops at the declared size, and checks the end of the stream and the CRC-32.
  public func extract(_ entry: Entry, sink: (UnsafeRawBufferPointer) throws -> Void) throws {
    let chunk = 256 * 1024
    var crc = CRC32()
    var produced: UInt64 = 0
    func emit(_ pointer: UnsafeRawBufferPointer) throws {
      if Task.isCancelled { throw ImportError.cancelled }
      produced += UInt64(pointer.count)
      guard produced <= entry.uncompressed else { throw ImportError.damagedZip }
      crc.update(pointer)
      try sink(pointer)
    }
    let input = UnsafeMutablePointer<UInt8>.allocate(capacity: chunk)
    defer { input.deallocate() }
    if entry.method == 0 {
      var offset: UInt64 = 0
      while offset < entry.compressed {
        let n = Int(min(UInt64(chunk), entry.compressed - offset))
        guard try SafeFS.readAt(fd, input, n, entry.dataOffset + offset) == n else { throw ImportError.damagedZip }
        try emit(UnsafeRawBufferPointer(start: input, count: n))
        offset += UInt64(n)
      }
    } else if entry.compressed == 0 {
      guard entry.uncompressed == 0 else { throw ImportError.damagedZip }
    } else {
      let output = UnsafeMutablePointer<UInt8>.allocate(capacity: chunk)
      defer { output.deallocate() }
      let scratch = UnsafeMutablePointer<UInt8>.allocate(capacity: 1)
      defer { scratch.deallocate() }
      var stream = compression_stream(dst_ptr: scratch, dst_size: 0, src_ptr: UnsafePointer(scratch), src_size: 0, state: nil)
      guard compression_stream_init(&stream, COMPRESSION_STREAM_DECODE, COMPRESSION_ZLIB) == COMPRESSION_STATUS_OK else { throw ImportError.damagedZip }
      defer { compression_stream_destroy(&stream) }
      var remaining = entry.compressed
      var offset: UInt64 = 0
      var finished = false
      while !finished {
        if stream.src_size == 0 && remaining > 0 {
          let n = Int(min(UInt64(chunk), remaining))
          guard try SafeFS.readAt(fd, input, n, entry.dataOffset + offset) == n else { throw ImportError.damagedZip }
          stream.src_ptr = UnsafePointer(input)
          stream.src_size = n
          offset += UInt64(n)
          remaining -= UInt64(n)
        }
        let before = stream.src_size
        stream.dst_ptr = output
        stream.dst_size = chunk
        let status = compression_stream_process(&stream, remaining == 0 ? Int32(COMPRESSION_STREAM_FINALIZE.rawValue) : 0)
        let made = chunk - stream.dst_size
        if made > 0 { try emit(UnsafeRawBufferPointer(start: output, count: made)) }
        switch status {
        case COMPRESSION_STATUS_OK:
          if made == 0 && stream.src_size == before && remaining == 0 { throw ImportError.damagedZip }
        case COMPRESSION_STATUS_END:
          finished = true
          guard stream.src_size == 0, remaining == 0 else { throw ImportError.damagedZip }
        default: throw ImportError.damagedZip
        }
      }
    }
    guard produced == entry.uncompressed, crc.value == entry.crc else { throw ImportError.damagedZip }
  }
}
/// CRC-32 (the zip polynomial), table-driven.
struct CRC32 {
  private static let table: [UInt32] = (0..<256).map { n in
    var c = UInt32(n)
    for _ in 0..<8 { c = c & 1 == 1 ? 0xEDB8_8320 ^ (c >> 1) : c >> 1 }
    return c
  }
  private var state: UInt32 = 0xFFFF_FFFF
  mutating func update(_ bytes: UnsafeRawBufferPointer) {
    for byte in bytes { state = Self.table[Int((state ^ UInt32(byte)) & 0xFF)] ^ (state >> 8) }
  }
  var value: UInt32 { ~state }
}
