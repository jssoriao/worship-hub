import AVFoundation
import MediaPlayer
import Observation
import WorshipHubAudio
import WorshipHubKit
import WorshipHubMusic

/// The open song: its stems on the device, the player, and the lock screen's Now Playing controls.
@MainActor @Observable
final class PlayerModel {
  enum Phase: Equatable {
    case idle
    /// downloading what the first play needs
    case loading(done: Int, of: Int)
    case ready
    case failed(String)
    /// on mobile data, the stems wait for a yes (about this many bytes)
    case askingMobileData(Int64?)
  }

  private(set) var phase: Phase = .idle
  private(set) var song: Song?
  private(set) var audio: SongAudio?
  private(set) var stems: [SongStem] = []
  private(set) var mix: [MixState] = []
  private(set) var gains: [Float] = []
  private(set) var loaded: [Bool] = []
  private(set) var isPlaying = false
  private(set) var position: Double = 0
  private(set) var duration: Double = 0
  private(set) var key = 0
  private(set) var tempo = 1.0
  private(set) var clickOn = false

  private let player = StemPlayer()
  private var startKey: Int?
  let files: StemFiles
  private let saved: SavedStore
  /// songs whose stems may come over mobile data this time
  private var allowedOnMobileData: Set<String> = []
  private var loadTask: Task<Void, Never>?
  /// where to be once the song is ready again (it was reopened)
  private var resumeAt: Double?
  private var partsTask: Task<Void, Never>?
  private var ticker: Task<Void, Never>?

  /// songs on this device only (no account): their stems are files here
  private let device: DeviceLibrary

  init(api: WorshipHub, saved: SavedStore, files: StemFiles, device: DeviceLibrary) {
    self.device = device
    self.files = files
    self.saved = saved
    self.api = api
    player.onEnd = { [weak self] in self?.ended() }
    setUpSession()
    setUpRemote()
  }

  private let api: WorshipHub

  /// The key it sounds in now, "E" or "G (+3)".
  var keyLabel: String? {
    guard let base = audio?.key ?? song?.key, !base.isEmpty else { return nil }
    let moved = Key(base)?.shifted(by: key).name ?? base
    return key == 0 ? base : "\(moved) (\(key > 0 ? "+" : "")\(key))"
  }

  /// The tempo it plays at now, "72 bpm" or "79 bpm (110 %)".
  var tempoLabel: String {
    let percent = Int((tempo * 100).rounded())
    guard let bpm = audio?.bpm ?? song?.bpm, bpm > 0 else { return "\(percent) %" }
    let now = Int((bpm * tempo).rounded())
    return percent == 100 ? "\(now) bpm" : "\(now) bpm (\(percent) %)"
  }

  // MARK: Opening a song

  /// Opens a song, in `key` (semitones from the recording) when given (a service's key), else the key saved for it.
  func open(_ song: Song, key: Int? = nil) {
    guard song.id != self.song?.id else {
      if let key { setKey(key) }
      return
    }
    close()
    self.song = song
    startKey = key
    Self.lastSongId = song.id
    phase = .loading(done: 0, of: 0)
    loadTask = Task { await load(song) }
  }

  /// Opens the song again from its (new) manifest, at the same place, paused.
  func reopen() {
    guard let song else { return }
    let at = position
    close()
    resumeAt = at
    open(song)
  }

  /// The network is back: a church song that failed to open (not downloaded while offline) is tried again.
  func retryAfterReconnect() {
    guard case .failed = phase, let song, !song.isOnDevice else { return }
    reopen()
  }

  /// Signed out: nothing of the songs stays on the device.
  func forgetEverything() async {
    // a song of this device's library stays open: signing out of a church does not touch it
    if song?.isOnDevice != true { dismiss() }
    allowedOnMobileData = []
    await files.removeAll()
    SongPrefs.forgetChurchSongs()
  }
  /// Whether the open song has beats (the click needs them).
  var hasBeats: Bool { !(audio?.beats.isEmpty ?? true) }
  /// The song's details changed (a rename): the dock and the page show the new ones.
  func rename(_ renamed: Song) {
    if song?.id == renamed.id {
      song = renamed
      updateNowPlaying()
    }
  }
  /// Where the song is now, read at once (for tapping along).
  var livePosition: Double { player.position }
  func seekTo(_ seconds: Double) {
    player.seek(to: seconds)
    sync()
  }
  func playFromStart() {
    seekTo(0)
    if !player.isPlaying { togglePlay() }
  }

  /// The answer to "Download on mobile data?": yes (this song, or always), or not now.
  func answerMobileData(_ yes: Bool, always: Bool = false) {
    guard let song, case .askingMobileData = phase else { return }
    guard yes else {
      phase = .failed("Waiting for Wi-Fi.")
      return
    }
    if always { OfflinePrefs.stemsOnMobileData = true }
    allowedOnMobileData.insert(song.id)
    phase = .loading(done: 0, of: 0)
    loadTask = Task { await load(song) }
  }

  /// Stems may download now: not on mobile data, or it was allowed.
  private func mayDownload(_ songId: String) -> Bool {
    !Connection.shared.metered || OfflinePrefs.stemsOnMobileData || allowedOnMobileData.contains(songId)
  }

  /// The quality to play a song in: the one chosen in Storage; on Auto, a quality already on the device, else data saver on
  /// mobile data and standard on Wi-Fi.
  static func audio(_ manifest: Data, songId: String, api: WorshipHub, files: StemFiles) async throws -> SongAudio {
    let read = { (quality: String) in try SongAudio.read(manifest: manifest, songId: songId, baseURL: api.baseURL, quality: quality) }
    let chosen = OfflinePrefs.quality
    if chosen != .auto { return try read(chosen.rawValue) }
    let ids = try read("standard").tiers.map(\.id)
    for quality in ["standard", "saver"] where ids.contains(quality) {
      let audio = try read(quality)
      if await files.has(firstStems(audio), in: audio) { return audio }
    }
    return try read(Connection.shared.metered ? "saver" : "standard")
  }

  /// The stems the first play needs (combined stems, not their parts).
  static func firstStems(_ audio: SongAudio) -> [SongStem] {
    let lazy = Mix.lazyFlags(audio.stems.map { StemLayout(group: $0.group, mix: $0.mix) })
    return audio.stems.indices.filter { !lazy[$0] }.map { audio.stems[$0] }
  }

  /// The stems manifest: the saved copy at once (checked with the server meanwhile, used next time), else downloaded.
  private func manifest(_ songId: String) async throws -> Data {
    let path = "stems/manifest.json"
    if let data = await saved.file(songId, path) {
      Task { [saved, api] in _ = try? await saved.refreshFile(api, songId, path) }
      return data
    }
    guard let data = try await saved.refreshFile(api, songId, path) else { throw APIError.refused("This song has no stems yet.") }
    return data
  }

  /// The song open last, so it is back in the dock after the app starts again.
  static var lastSongId: String? {
    get { UserDefaults.standard.string(forKey: "player.lastSong") }
    set { UserDefaults.standard.set(newValue, forKey: "player.lastSong") }
  }

  /// Closes the song: the dock goes away.
  func dismiss() {
    close()
    Self.lastSongId = nil
  }

  func close() {
    clickBeforePreview = nil
    loadTask?.cancel()
    partsTask?.cancel()
    player.stop()
    isPlaying = false
    position = 0
    stems = []
    audio = nil
    song = nil
    phase = .idle
    stopTicking()
    MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
  }

  private func load(_ song: Song) async {
    do {
      let audio: SongAudio
      if song.isOnDevice {
        guard let found = await device.audio(song.id) else { throw APIError.refused("This song is no longer on this device.") }
        audio = found
      } else {
        audio = try await Self.audio(try await manifest(song.id), songId: song.id, api: api, files: files)
      }
      guard !Task.isCancelled else { return }
      if !mayDownload(song.id), !(await files.has(Self.firstStems(audio), in: audio)) {
        phase = .askingMobileData(audio.bytes)
        return
      }
      if !song.isOnDevice { await files.touch(song.id) }
      self.audio = audio
      stems = audio.stems
      let lazy = Mix.lazyFlags(audio.stems.map { StemLayout(group: $0.group, mix: $0.mix) })
      let first = audio.stems.indices.filter { !lazy[$0] }
      var urls: [URL?] = Array(repeating: nil, count: audio.stems.count)
      for i in audio.stems.indices where lazy[i] { urls[i] = await files.saved(audio.stems[i], in: audio) }
      var done = 0
      phase = .loading(done: 0, of: first.count)
      // three at a time: enough to fill the connection, few enough for the first ones to finish soon
      try await withThrowingTaskGroup(of: (Int, URL).self) { group in
        var next = first.makeIterator()
        for _ in 0..<3 {
          guard let i = next.next() else { break }
          group.addTask { [files] in (i, try await files.file(for: audio.stems[i], in: audio)) }
        }
        while let (i, url) = try await group.next() {
          urls[i] = url
          done += 1
          phase = .loading(done: done, of: first.count)
          if let j = next.next() { group.addTask { [files] in (j, try await files.file(for: audio.stems[j], in: audio)) } }
        }
      }
      guard !Task.isCancelled else { return }
      try player.load(
        zip(audio.stems, urls).map { PlayerStem(name: $0.name, group: $0.group, mix: $0.mix, file: $1) },
        beats: audio.beats.map { ClickBeat(time: $0.time, downbeat: $0.downbeat) }
      )
      player.setClick(on: clickOn && !audio.beats.isEmpty)
      player.setKey(startKey ?? SongPrefs.key(song.id))
      player.setTempo(SongPrefs.tempo(song.id))
      duration = player.duration
      if let at = resumeAt { player.seek(to: at) }
      resumeAt = nil
      sync()
      phase = .ready
      updateNowPlaying()
      fetchParts()
      #if DEBUG
        // testing in the simulator: WORSHIPHUB_AUTOPLAY=1 starts playing once the song is ready
        let env = ProcessInfo.processInfo.environment
        if let at = env["WORSHIPHUB_SEEK"].flatMap(Double.init) { seek(to: at) }
        if env["WORSHIPHUB_AUTOPLAY"] == "1" { play() }
      #endif
    } catch is CancellationError {
    } catch {
      if !Task.isCancelled { phase = .failed(error.isOffline || error.isUnreachable ? "This song isn't downloaded yet. Connect once to open it." : error.message) }
    }
  }

  /// Parts of combined stems come after the first play is ready: the ones the mix needs first, then warm ones, then the rest.
  private func fetchParts() {
    guard let audio else { return }
    partsTask?.cancel()
    partsTask = Task {
      while !Task.isCancelled {
        let missing = audio.stems.indices.filter { !player.stems[$0].hasFile }
        let needed = player.needed.first(where: missing.contains)
        // on mobile data without a yes, only a part the mix needs now
        let next = needed ?? (mayDownload(audio.songId) ? player.warm.first(where: missing.contains) ?? missing.first : nil)
        guard let i = next else { return }
        // what the mix needs now goes first; the rest waits behind other traffic
        guard let url = try? await files.file(for: audio.stems[i], in: audio, urgent: needed != nil), !Task.isCancelled else { return }
        try? player.setFile(url, for: i)
        note("part \(audio.stems[i].name) arrived")
        #if DEBUG
          if player.isPlaying { checkStep() }
        #endif
        sync()
      }
    }
  }

  // MARK: Transport

  func togglePlay() {
    isPlaying ? pause() : play()
  }

  func play() {
    guard phase == .ready else { return }
    try? AVAudioSession.sharedInstance().setActive(true)
    do {
      try player.play()
    } catch {
      phase = .failed(error.message)
      return
    }
    note("play")
    sync()
    startTicking()
    updateNowPlaying()
    #if DEBUG
      checkStep()
    #endif
  }

  #if DEBUG
    /// Testing on a device: a second after a start, how far each stem is from the first (milliseconds), in the console.
    private func checkStep() {
      Task {
        try? await Task.sleep(for: .seconds(1))
        let at = player.stemPositions
        guard let first = at.compactMap({ $0 }).first else { return }
        let gaps = zip(stems, at).map { stem, t in "\(stem.name)=\(t.map { String(format: "%.1f", ($0 - first) * 1000) } ?? "-")" }
        print("[step] ms from \(stems.first?.name ?? ""): \(gaps.joined(separator: " "))")
      }
    }
  #endif

  func pause() {
    player.pause()
    note("pause")
    sync()
    stopTicking()
    updateNowPlaying()
  }

  func seek(to seconds: Double) {
    player.seek(to: seconds)
    note("seek")
    sync()
    updateNowPlaying()
    #if DEBUG
      if isPlaying { checkStep() }
    #endif
  }

  func skip(_ seconds: Double) {
    seek(to: player.position + seconds)
  }

  private func ended() {
    sync()
    stopTicking()
    updateNowPlaying()
  }

  // MARK: Mix, key, tempo, click

  func toggleMute(_ i: Int) { change(i) { $0.muted.toggle() } }
  func toggleSolo(_ i: Int) { change(i) { $0.solo.toggle() } }
  func setVolume(_ i: Int, _ volume: Float) { change(i) { $0.volume = volume } }

  private func change(_ i: Int, _ edit: (inout MixState) -> Void) {
    guard player.mix.indices.contains(i) else { return }
    var state = player.mix[i]
    edit(&state)
    player.setMix(state, for: i)
    note("mix \(stems[i].name) muted \(state.muted) solo \(state.solo) volume \(String(format: "%.2f", state.volume)) -> playing \(zip(stems, player.gains).filter { $1 > 0 }.map { $0.0.name })")
    sync()
    // a part the new mix needs goes to the front of the downloads
    if !player.needed.isEmpty { fetchParts() }
  }

  /// Back to the mix as recorded: every stem at full volume, nothing muted or soloed.
  func resetMix() {
    for i in player.mix.indices { player.setMix(MixState(), for: i) }
    sync()
  }

  func stepKey(_ by: Int) { setKey(player.key + by) }

  /// The key, semitones from the recording; the chart shows the same.
  func setKey(_ semitones: Int) {
    player.setKey(semitones)
    note("key")
    if let song { SongPrefs.setKey(player.key, for: song.id) }
    sync()
  }

  #if DEBUG
    /// Testing on a device: what happened, in the console.
    private func note(_ what: String) {
      print("[player] \(what) at \(String(format: "%.2f", player.position)) key \(player.key) tempo \(String(format: "%.2f", player.tempo)) playing \(player.isPlaying)")
    }
  #else
    private func note(_ what: String) {}
  #endif

  /// One step faster (+1) or slower (-1): a whole BPM when the tempo is known, else 5 %, like the web.
  func stepTempo(_ dir: Int) {
    let bpm = audio?.bpm ?? song?.bpm ?? 0
    let next = bpm > 0 ? ((bpm * player.tempo).rounded() + Double(dir)) / bpm : ((player.tempo * 20).rounded() + Double(dir)) / 20
    let clamped = min(StemPlayer.tempoRange.upperBound, max(StemPlayer.tempoRange.lowerBound, next))
    let snapped = abs(clamped - 1) < 1e-6 || (bpm > 0 && (bpm * clamped).rounded() == bpm.rounded()) ? 1 : clamped
    player.setTempo(snapped)
    note("tempo")
    if let song { SongPrefs.setTempo(player.tempo, for: song.id) }
    sync()
    updateNowPlaying()
  }

  func resetKeyAndTempo() {
    player.setKey(0)
    player.setTempo(1)
    if let song {
      SongPrefs.setKey(0, for: song.id)
      SongPrefs.setTempo(1, for: song.id)
    }
    sync()
    updateNowPlaying()
  }

  /// Plays the click over the song with beats that are not saved yet (the beat sheet's Preview).
  func previewBeats(_ set: BeatSet) {
    guard phase == .ready else { return }
    if clickBeforePreview == nil { clickBeforePreview = player.clickOn }
    player.setBeats(set.clickBeats.map { ClickBeat(time: $0.time, downbeat: $0.downbeat) })
    player.setClick(on: true)
    sync()
  }
  /// The saved beats and the click as they were before the preview.
  func endPreview() {
    guard let was = clickBeforePreview else { return }
    clickBeforePreview = nil
    guard let audio, phase == .ready else { return }
    player.setBeats(audio.beats.map { ClickBeat(time: $0.time, downbeat: $0.downbeat) })
    player.setClick(on: was && !audio.beats.isEmpty)
    sync()
  }
  private var clickBeforePreview: Bool?
  func toggleClick() {
    player.setClick(on: !player.clickOn)
    sync()
  }

  private func sync() {
    mix = player.mix
    gains = player.gains
    loaded = player.stems.map(\.hasFile)
    isPlaying = player.isPlaying
    position = player.position
    key = player.key
    tempo = player.tempo
    clickOn = player.clickOn
  }

  private func startTicking() {
    ticker?.cancel()
    ticker = Task {
      while !Task.isCancelled {
        // the end is noticed here too, so the button and the position are right even if the player's own signal is missed
        player.checkEnd()
        position = player.position
        isPlaying = player.isPlaying
        try? await Task.sleep(for: .milliseconds(100))
      }
    }
  }

  private func stopTicking() {
    ticker?.cancel()
    ticker = nil
  }

  // MARK: Audio session and the lock screen

  private func setUpSession() {
    let session = AVAudioSession.sharedInstance()
    try? session.setCategory(.playback, mode: .default, options: [])
    let center = NotificationCenter.default
    #if DEBUG
      center.addObserver(forName: .AVAudioEngineConfigurationChange, object: nil, queue: .main) { _ in print("[player] audio engine configuration changed (route or format)") }
    #endif
    center.addObserver(forName: AVAudioSession.interruptionNotification, object: session, queue: .main) { [weak self] note in
      let began = (note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt) == AVAudioSession.InterruptionType.began.rawValue
      MainActor.assumeIsolated { if began { self?.pause() } }
    }
    center.addObserver(forName: AVAudioSession.routeChangeNotification, object: session, queue: .main) { [weak self] note in
      // headphones out: stop, as every player does, instead of playing out loud
      let reason = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
      MainActor.assumeIsolated { if reason == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue { self?.pause() } }
    }
  }

  private func setUpRemote() {
    let remote = MPRemoteCommandCenter.shared()
    remote.playCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.play() }; return .success }
    remote.pauseCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.pause() }; return .success }
    remote.togglePlayPauseCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.togglePlay() }; return .success }
    remote.skipForwardCommand.preferredIntervals = [5]
    remote.skipBackwardCommand.preferredIntervals = [5]
    remote.skipForwardCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.skip(5) }; return .success }
    remote.skipBackwardCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.skip(-5) }; return .success }
    remote.changePlaybackPositionCommand.addTarget { [weak self] event in
      guard let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
      MainActor.assumeIsolated { self?.seek(to: event.positionTime) }
      return .success
    }
  }

  private func updateNowPlaying() {
    guard let song, phase == .ready else { return }
    MPNowPlayingInfoCenter.default().nowPlayingInfo = [
      MPMediaItemPropertyTitle: song.title,
      MPMediaItemPropertyArtist: song.artist ?? "",
      MPMediaItemPropertyPlaybackDuration: duration,
      MPNowPlayingInfoPropertyElapsedPlaybackTime: player.position,
      MPNowPlayingInfoPropertyPlaybackRate: player.isPlaying ? player.tempo : 0,
      MPNowPlayingInfoPropertyDefaultPlaybackRate: 1.0,
    ]
  }
}

extension PlayerStem {
  var hasFile: Bool { file != nil }
}
