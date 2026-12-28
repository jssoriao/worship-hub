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
  private let files: StemFiles
  private var loadTask: Task<Void, Never>?
  private var partsTask: Task<Void, Never>?
  private var ticker: Task<Void, Never>?

  init(api: WorshipHub) {
    files = StemFiles(api: api)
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
    phase = .loading(done: 0, of: 0)
    loadTask = Task { await load(song) }
  }

  /// Signed out: nothing of the songs stays on the device.
  func forgetEverything() async {
    close()
    await files.removeAll()
    SongPrefs.forget()
  }

  func close() {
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
      let audio = try await api.songAudio(song.id)
      guard !Task.isCancelled else { return }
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
      player.setClick(on: clickOn)
      player.setKey(startKey ?? SongPrefs.key(song.id))
      player.setTempo(SongPrefs.tempo(song.id))
      duration = player.duration
      sync()
      phase = .ready
      updateNowPlaying()
      fetchParts()
      #if DEBUG
        // testing in the simulator: WORSHIPHUB_AUTOPLAY=1 starts playing once the song is ready
        if ProcessInfo.processInfo.environment["WORSHIPHUB_AUTOPLAY"] == "1" { play() }
      #endif
    } catch is CancellationError {
    } catch {
      if !Task.isCancelled { phase = .failed(error.localizedDescription) }
    }
  }

  /// Parts of combined stems come after the first play is ready: the ones the mix needs first, then warm ones, then the rest.
  private func fetchParts() {
    guard let audio else { return }
    partsTask?.cancel()
    partsTask = Task {
      while !Task.isCancelled {
        let missing = audio.stems.indices.filter { !player.stems[$0].hasFile }
        guard let i = player.needed.first(where: missing.contains) ?? player.warm.first(where: missing.contains) ?? missing.first else { return }
        guard let url = try? await files.file(for: audio.stems[i], in: audio), !Task.isCancelled else { return }
        try? player.setFile(url, for: i)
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
      phase = .failed(error.localizedDescription)
      return
    }
    sync()
    startTicking()
    updateNowPlaying()
  }

  func pause() {
    player.pause()
    sync()
    stopTicking()
    updateNowPlaying()
  }

  func seek(to seconds: Double) {
    player.seek(to: seconds)
    sync()
    updateNowPlaying()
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
    if let song { SongPrefs.setKey(player.key, for: song.id) }
    sync()
  }

  /// One step faster (+1) or slower (-1): a whole BPM when the tempo is known, else 5 %, like the web.
  func stepTempo(_ dir: Int) {
    let bpm = audio?.bpm ?? song?.bpm ?? 0
    let next = bpm > 0 ? ((bpm * player.tempo).rounded() + Double(dir)) / bpm : ((player.tempo * 20).rounded() + Double(dir)) / 20
    let clamped = min(StemPlayer.tempoRange.upperBound, max(StemPlayer.tempoRange.lowerBound, next))
    let snapped = abs(clamped - 1) < 1e-6 || (bpm > 0 && (bpm * clamped).rounded() == bpm.rounded()) ? 1 : clamped
    player.setTempo(snapped)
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
