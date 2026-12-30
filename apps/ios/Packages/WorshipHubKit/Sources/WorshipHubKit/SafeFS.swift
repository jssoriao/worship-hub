import Foundation
import Darwin
/// File access that never follows a link and never reopens by an absolute path: a folder is opened once and everything under
/// it is reached with `openat` from that descriptor.
enum SafeFS {
  enum Kind { case file, directory, other }
  struct Item { let name: String; let kind: Kind; let size: Int64; let isLink: Bool }
  static func openFile(_ path: String) throws -> (fd: Int32, size: Int64) {
    let fd = open(path, O_RDONLY | O_NOFOLLOW | O_CLOEXEC)
    guard fd >= 0 else { throw errno == ELOOP ? ImportError.damaged : ImportError.icloudOr(errno) }
    var info = stat()
    guard fstat(fd, &info) == 0, (info.st_mode & S_IFMT) == S_IFREG else { close(fd); throw ImportError.damaged }
    return (fd, Int64(info.st_size))
  }
  static func openRoot(_ path: String) throws -> Int32 {
    let fd = open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC)
    guard fd >= 0 else { throw ImportError.icloudOr(errno) }
    return fd
  }
  /// Opens `components` under `root`: every parent a directory, the leaf a regular file, no link anywhere.
  static func openUnder(_ root: Int32, _ components: [String]) throws -> (fd: Int32, size: Int64) {
    guard !components.isEmpty, components.allSatisfy({ validComponent($0) }) else { throw ImportError.damaged }
    var current = dup(root)
    guard current >= 0 else { throw ImportError.damaged }
    for name in components.dropLast() {
      let next = openat(current, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC)
      close(current)
      guard next >= 0 else { throw ImportError.changed }
      current = next
    }
    let fd = openat(current, components.last!, O_RDONLY | O_NOFOLLOW | O_CLOEXEC)
    close(current)
    guard fd >= 0 else { throw ImportError.changed }
    var info = stat()
    guard fstat(fd, &info) == 0, (info.st_mode & S_IFMT) == S_IFREG else { close(fd); throw ImportError.changed }
    return (fd, Int64(info.st_size))
  }
  static func validComponent(_ name: String) -> Bool {
    !name.isEmpty && name != "." && name != ".." && !name.contains("/") && !name.utf8.contains(0)
  }
  /// The entries of the directory `dir` (a descriptor), links reported as links.
  static func list(_ dir: Int32) throws -> [Item] {
    let copy = dup(dir)
    guard copy >= 0, let handle = fdopendir(copy) else { if copy >= 0 { close(copy) }; throw ImportError.damaged }
    defer { closedir(handle) }
    var items: [Item] = []
    while let entry = readdir(handle) {
      let name = withUnsafePointer(to: &entry.pointee.d_name) { $0.withMemoryRebound(to: CChar.self, capacity: Int(NAME_MAX) + 1) { String(cString: $0) } }
      if name == "." || name == ".." { continue }
      var info = stat()
      guard fstatat(dir, name, &info, AT_SYMLINK_NOFOLLOW) == 0 else { continue }
      let type = info.st_mode & S_IFMT
      items.append(Item(name: name, kind: type == S_IFREG ? .file : type == S_IFDIR ? .directory : .other, size: Int64(info.st_size), isLink: type == S_IFLNK))
    }
    return items
  }
  static func openDirectory(_ parent: Int32, _ name: String) -> Int32? {
    guard validComponent(name) else { return nil }
    let fd = openat(parent, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC)
    return fd >= 0 ? fd : nil
  }
  static func readAt(_ fd: Int32, _ buffer: UnsafeMutableRawPointer, _ count: Int, _ offset: UInt64) throws -> Int {
    var done = 0
    while done < count {
      let n = pread(fd, buffer + done, count - done, off_t(offset + UInt64(done)))
      if n < 0 { if errno == EINTR { continue }; throw ImportError.damaged }
      if n == 0 { break }
      done += n
    }
    return done
  }
  static func writeAll(_ fd: Int32, _ buffer: UnsafeRawPointer, _ count: Int) throws {
    var done = 0
    while done < count {
      let n = write(fd, buffer + done, count - done)
      if n < 0 { if errno == EINTR { continue }; throw errno == ENOSPC ? ImportError.noSpace : ImportError.damaged }
      done += n
    }
  }
  /// A new file that must not exist yet.
  static func create(_ path: String) throws -> Int32 {
    let fd = open(path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0o600)
    guard fd >= 0 else { throw errno == ENOSPC ? ImportError.noSpace : ImportError.damaged }
    return fd
  }
}
extension ImportError {
  /// A failed open: a file that is only a placeholder in iCloud reads as such; anything else is damage.
  static func icloudOr(_ code: Int32) -> ImportError { code == ENOENT ? .changed : .damaged }
}
/// iCloud placeholders: `.name.icloud` stubs.
public enum ICloudStub {
  public static func isStub(_ name: String) -> Bool { name.hasPrefix(".") && name.hasSuffix(".icloud") && name.count > ".icloud".count + 1 }
  /// the name of the real file a stub stands for
  public static func realName(_ stub: String) -> String { String(stub.dropFirst().dropLast(".icloud".count)) }
}
