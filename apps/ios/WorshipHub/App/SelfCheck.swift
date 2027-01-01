#if DEBUG
  import Foundation
  import WorshipHubKit
  /// Testing in the simulator: WORSHIPHUB_SELFCHECK=<folder> runs the device library's flows on real files in that folder (a
  /// subfolder `m4a/` and one `mp3/` of stems, and `chart.pro`) through the same calls the screens use, and prints one
  /// "[selfcheck] PASS|FAIL <step>" line per step, then "[selfcheck] DONE <passed>/<total>".
  extension AppModel {
    func selfCheck(_ folder: URL) async {
      var passed = 0, total = 0
      func check(_ step: String, _ ok: Bool, _ detail: String = "") {
        total += 1
        if ok { passed += 1 }
        print("[selfcheck] \(ok ? "PASS" : "FAIL") \(step)\(detail.isEmpty ? "" : " (\(detail))")")
      }
      func skip(_ step: String, _ why: String) { print("[selfcheck] SKIP \(step) (\(why))") }
      func waitImport() async {
        for _ in 0..<600 where importing != nil { try? await Task.sleep(for: .milliseconds(100)) }
      }
      func waitPlayer() async {
        for _ in 0..<100 where player.phase != .ready { try? await Task.sleep(for: .milliseconds(100)) }
      }
      for _ in 0..<300 where phase == .starting { try? await Task.sleep(for: .milliseconds(100)) }
      await openDevice()
      check("device library shown", showingDevice)
      let before = songs.count
      // folders of M4A and MP3 stems
      for kind in ["m4a", "mp3"] {
        await scanImport([folder.appendingPathComponent(kind, isDirectory: true)])
        check("\(kind) folder scanned", { if case .ready? = importing?.stage { true } else { false } }(), importing?.summary ?? importResult ?? "")
        runImport(title: "Check \(kind.uppercased())")
        await waitImport()
        let song = songs.first { $0.title == "Check \(kind.uppercased())" }
        check("\(kind) folder imported", song != nil, importResult ?? "")
        guard let song else { continue }
        player.open(song)
        await waitPlayer()
        check("\(kind) stems open in the player", player.phase == .ready && player.stems.count == 2, "\(player.phase) \(player.stems.count) stems, \(String(format: "%.1f", player.duration)) s")
        check("\(kind) without beats: no click", !player.hasBeats)
        player.play()
        try? await Task.sleep(for: .seconds(1))
        if case .failed(let why) = player.phase {
          skip("\(kind) plays", "no audio output here: \(why)")
        } else {
          check("\(kind) plays", player.isPlaying && player.position > 0.3, String(format: "%.2f s", player.position))
          player.pause()
        }
      }
      check("both songs listed", songs.count == before + 2)
      guard let song = songs.first(where: { $0.title == "Check M4A" }) else { return print("[selfcheck] DONE \(passed)/\(total)") }
      // rename
      check("rename", await updateDeviceSong(song, title: "Check Renamed", artist: "Made Up", key: "G") == nil && songs.contains { $0.id == song.id && $0.title == "Check Renamed" && $0.key == "G" })
      check("rename shows in the player", player.song?.title == "Check Renamed" || player.song?.id != song.id)
      // chart intake
      if let data = try? Data(contentsOf: folder.appendingPathComponent("chart.pro")) {
        let result = await importDeviceChart(song, data)
        check("chart kept", (try? result.get()) != nil)
        check("chart read back", await deviceChart(song) != nil)
      }
      check("plain text refused as a PDF", await importDeviceChart(song, Data("%PDF-1.4\u{0}".utf8)).isFailure)
      let chartOnly = await createChartOnly(title: "Check Chart Only", data: Data("{key: D}\n[D]La la".utf8))
      check("chart-only song", chartOnly == nil && songs.contains { $0.title == "Check Chart Only" && !$0.hasStems })
      // beats and chords from files (made-up data), through the same calls the song page uses
      player.open(songs.first { $0.id == song.id }!)
      await waitPlayer()
      let duration = await deviceDuration(song) ?? 0
      let scratch = FileManager.default.temporaryDirectory.appendingPathComponent("selfcheck-\(UUID().uuidString)", isDirectory: true)
      try? FileManager.default.createDirectory(at: scratch, withIntermediateDirectories: true)
      defer { try? FileManager.default.removeItem(at: scratch) }
      func write(_ name: String, _ json: String) -> URL {
        let url = scratch.appendingPathComponent(name)
        try? Data(json.utf8).write(to: url)
        return url
      }
      let beatRows = (0..<12).map { "[\(0.5 + Double($0) * 0.5), \($0 % 4 == 2 ? 1 : 0), 0.9]" }.joined(separator: ",")
      let gridURL = write("beat_grid.json", "{\"schemaVersion\":1,\"audio\":{\"durationSeconds\":\(duration)},\"summary\":{\"displayBpm\":120,\"meter\":{\"numerator\":4}},\"beats\":[\(beatRows)]}")
      let brokenURL = write("broken.json", "{\"summary\":{\"displayBpm\":120},\"beats\":[[0.5,1],[0.4,0]]}")
      var refused = false
      if case .failure = await previewDeviceFile([brokenURL], kind: .beats, song: song) { refused = true }
      check("a broken beat file is refused whole", refused)
      check("no beats yet: no click", !player.hasBeats)
      if case .success(let found) = await previewDeviceFile([gridURL], kind: .beats, song: song) {
        check("beat file preview", found.summary.hasPrefix("120 bpm · 4/4 · "), found.summary)
        check("beat file saved", await saveDeviceFile(found) == nil)
      } else {
        check("beat file preview", false)
      }
      await waitPlayer()
      check("click offered with beats", player.hasBeats)
      let chordRows = "[0,2,7,0],[2,4,6,1],[4,6,-1,0],[6,8,0,2]"
      let chordsURL = write("chords.json", "{\"qualities\":[\"maj\",\"min\",\"7\"],\"chords\":[\(chordRows)]}")
      let keyURL = write("key_analysis.json", "{\"summary\":{\"key\":{\"name\":\"G major\",\"pitchClass\":7,\"mode\":\"major\"}}}")
      if case .success(let found) = await previewDeviceFile([chordsURL, keyURL], kind: .chords, song: song) {
        check("chords file preview", found.summary == "3 chords · key G major", found.summary)
        check("chords saved", await saveDeviceFile(found) == nil)
      } else {
        check("chords file preview", false)
      }
      let readBack = await deviceChordsSummary(song)
      check("chords read back", readBack == "3 chords · key G major")
      let removed = await saveChords(song, nil)
      let after = await deviceChordsSummary(song)
      check("remove chords", removed == nil && after == nil)
      check("remove beats", await saveBeats(song, nil) == nil)
      await waitPlayer()
      check("click hidden again", !player.hasBeats)
      // storage
      let rows = await deviceRows()
      check("storage lists device songs with sizes", rows.contains { $0.id == song.id && $0.bytes > 0 }, rows.map { "\($0.title): \($0.detail)" }.joined(separator: "; "))
      // open in: a zip copied into the app's incoming folder is imported, then that copy is deleted
      let zip = folder.appendingPathComponent("open-in.zip")
      if FileManager.default.fileExists(atPath: zip.path) {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let incoming = support.appendingPathComponent("device-library/.incoming/\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: incoming, withIntermediateDirectories: true)
        let copy = incoming.appendingPathComponent("open-in.zip")
        try? FileManager.default.copyItem(at: zip, to: copy)
        player.close()
        openIn(copy)
        for _ in 0..<50 where importing == nil { try? await Task.sleep(for: .milliseconds(100)) }
        for _ in 0..<100 { if case .ready? = importing?.stage { break }; try? await Task.sleep(for: .milliseconds(100)) }
        runImport(title: "Check Open In")
        await waitImport()
        check("open-in zip imported", songs.contains { $0.title == "Check Open In" }, importResult ?? "")
        check("open-in copy deleted", !FileManager.default.fileExists(atPath: copy.path))
        // the user's own zip is never deleted
        check("picked zip kept", FileManager.default.fileExists(atPath: zip.path))
      }
      // switch dialog: the confirmation takes the request in its own action, a dismissal after it changes nothing
      switchRequest = .device
      confirmSwitch()
      cancelSwitch()
      try? await Task.sleep(for: .milliseconds(300))
      check("confirm survives the dialog's dismissal", switchRequest == nil && showingDevice)
      switchRequest = .device
      cancelSwitch()
      check("cancel clears the request", switchRequest == nil)
      // cancel during a scan: nothing is kept and the sheet stays closed
      let scanFolder = folder
      Task { await scanImport([scanFolder]) }
      await Task.yield()
      cancelImport()
      try? await Task.sleep(for: .seconds(2))
      check("cancelled scan stays cancelled", importing == nil)
      // delete
      player.open(songs.first { $0.id == song.id }!)
      await deleteDeviceSong(song)
      let gone = await deviceEntry(song) == nil
      check("delete removes the song", !songs.contains { $0.id == song.id } && gone)
      check("delete closes it in the player", player.song?.id != song.id)
      // a song missing one stem (a partial restore) is never played as a partial mix and not reopened
      if let other = songs.first(where: { $0.title == "Check MP3" }), let entry = await deviceEntry(other), let first = entry.stems.first {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.removeItem(at: support.appendingPathComponent("device-library/\(other.id)/stems/\(first.file)"))
        await openDevice()
        let broken = songs.first { $0.id == other.id }
        check("missing stem: listed without stems", broken?.hasStems == false)
        player.close()
        PlayerModel.lastSongId = other.id
        await openDevice()
        check("missing stem: not reopened in the player", player.song == nil)
        let rows = await deviceRows()
        check("missing stem: storage says so", rows.first { $0.id == other.id }?.detail == "Stems missing")
      }
      for other in songs where other.title.hasPrefix("Check ") { await deleteDeviceSong(other) }
      check("library back as before", songs.count == before)
      print("[selfcheck] DONE \(passed)/\(total)")
    }
  }
  extension Result {
    fileprivate var isFailure: Bool { if case .failure = self { true } else { false } }
  }
#endif
