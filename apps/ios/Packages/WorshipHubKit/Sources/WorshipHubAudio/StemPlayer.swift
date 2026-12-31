@preconcurrency import AVFoundation
import Foundation

/// One stem as the player gets it: a file on the device (or not yet, for a part that is still downloading).
public struct PlayerStem: Sendable, Hashable {
  public var name: String
  public var group: String
  /// the combined stem of its group (see Mix)
  public var mix: Bool
  public var file: URL?

  public init(name: String, group: String = "", mix: Bool = false, file: URL?) {
    self.name = name
    self.group = group
    self.mix = mix
    self.file = file
  }
}

/// A beat of the click track: its time in the song (seconds) and whether it starts a bar.
public struct ClickBeat: Sendable, Hashable {
  public var time: Double
  public var downbeat: Bool

  public init(time: Double, downbeat: Bool) {
    self.time = time
    self.downbeat = downbeat
  }
}

/// Plays a song's stems together, sample for sample, from files on the device.
///
/// Every stem has its own player node, all started at the same moment, into one mixer (the "bus") with the click. The bus
/// goes through one time-pitch unit (key and tempo for the whole song, off while both are at the recording's) to the output.
/// The players read the files from disk as they play, so memory stays small whatever the song's length.
/// It lives on the main actor; the audio itself is rendered by the engine on its own thread.
@MainActor
public final class StemPlayer {
  public static let keyRange = -6...6
  public static let tempoRange: ClosedRange<Double> = 0.7...1.3

  public let engine: AVAudioEngine
  private let bus = AVAudioMixerNode()
  private let timePitch = AVAudioUnitTimePitch()
  private let clickPlayer = AVAudioPlayerNode()
  private var players: [AVAudioPlayerNode] = []
  private var files: [AVAudioFile?] = []
  private(set) public var stems: [PlayerStem] = []
  private var layout: [StemLayout] = []
  private(set) public var mix: [MixState] = []
  private var beats: [ClickBeat] = []
  private var clickSounds: (accent: AVAudioPCMBuffer, beat: AVAudioPCMBuffer)?

  /// Song seconds at the moment the players started (or where they wait while paused).
  private var startTime: Double = 0
  /// Which player the position is read from (the first with a file).
  private var clock: AVAudioPlayerNode?
  private var clockRate: Double = 44_100
  /// Bumps on every start, so a finished segment of an earlier start is ignored.
  private var generation = 0

  public private(set) var isPlaying = false
  /// The longest stem, in seconds.
  public private(set) var duration: Double = 0
  public private(set) var key = 0
  public private(set) var tempo = 1.0
  public private(set) var clickOn = false
  public private(set) var clickVolume: Float = 0.8
  /// Called when the song plays to its end.
  public var onEnd: (() -> Void)?
  /// Parts the mix needs that are not on the device yet (see Mix.compute): the app downloads them, then calls `setFile`.
  public private(set) var needed: [Int] = []
  public private(set) var warm: [Int] = []

  public init(engine: AVAudioEngine = AVAudioEngine()) {
    self.engine = engine
    engine.attach(bus)
    engine.attach(timePitch)
    engine.attach(clickPlayer)
    engine.connect(bus, to: timePitch, format: nil)
    engine.connect(timePitch, to: engine.mainMixerNode, format: nil)
    engine.connect(clickPlayer, to: bus, format: nil)
    timePitch.bypass = true
  }

  // MARK: Loading

  /// Opens a song. Stems without a file yet (parts still downloading) stay silent until `setFile`.
  public func load(_ stems: [PlayerStem], beats: [ClickBeat] = []) throws {
    stop()
    for player in players {
      engine.detach(player)
    }
    players = []
    files = []
    self.stems = stems
    layout = stems.map { StemLayout(group: $0.group, mix: $0.mix) }
    mix = stems.map { _ in MixState() }
    self.beats = beats.sorted { $0.time < $1.time }
    startTime = 0
    for stem in stems {
      let player = AVAudioPlayerNode()
      engine.attach(player)
      let file = try stem.file.map { try AVAudioFile(forReading: $0) }
      engine.connect(player, to: bus, format: file?.processingFormat)
      players.append(player)
      files.append(file)
    }
    measure()
    prepareClick()
    applyMix()
  }

  /// A part has arrived: it joins at the current position.
  public func setFile(_ url: URL, for index: Int) throws {
    guard players.indices.contains(index) else { return }
    let file = try AVAudioFile(forReading: url)
    stems[index].file = url
    let player = players[index]
    if files[index]?.processingFormat != file.processingFormat {
      engine.disconnectNodeOutput(player)
      engine.connect(player, to: bus, format: file.processingFormat)
    }
    files[index] = file
    measure()
    if isPlaying, let join = joinPoint() {
      // the others keep going: this one starts on their timeline, a moment ahead, at the song time they will be at then
      schedule(index, from: join.song)
      player.play(at: join.at)
    }
    applyMix()
  }

  private func measure() {
    duration = files.compactMap { $0 }.map { Double($0.length) / $0.processingFormat.sampleRate }.max() ?? 0
    if let i = files.firstIndex(where: { $0 != nil }) {
      clock = players[i]
      clockRate = files[i]!.processingFormat.sampleRate
    } else {
      clock = nil
    }
  }

  // MARK: Transport

  /// Where the song is, in song seconds.
  public var position: Double {
    guard isPlaying, let clock, let nodeTime = clock.lastRenderTime, nodeTime.isSampleTimeValid || nodeTime.isHostTimeValid,
      let playerTime = clock.playerTime(forNodeTime: nodeTime)
    else { return startTime }
    return min(duration, startTime + max(0, Double(playerTime.sampleTime) / clockRate))
  }

  /// Where each stem's player is in the song right now (seconds), nil for one not playing. While they play in step these are
  /// the same: a check for testing on a device.
  public var stemPositions: [Double?] {
    players.enumerated().map { i, player in
      guard isPlaying, let file = files[i], let now = player.lastRenderTime, now.isSampleTimeValid || now.isHostTimeValid,
        let t = player.playerTime(forNodeTime: now), t.sampleTime >= 0
      else { return nil }
      return startTime + Double(t.sampleTime) / file.processingFormat.sampleRate
    }
  }

  public func play() throws {
    guard !isPlaying, clock != nil else { return }
    if !engine.isRunning { try engine.start() }
    if startTime >= duration { startTime = 0 }
    start(from: startTime)
  }

  public func pause() {
    guard isPlaying else { return }
    startTime = position
    halt()
  }

  /// Ends the song when the playhead has reached its end (the longest stem's): everything stops and the next play starts
  /// from the beginning, as on the web. Called when the clock's stem has played out, and by the screen's playhead tick, so
  /// a stem that ends early or a callback that never comes cannot leave it "playing" at the end.
  public func checkEnd() {
    guard isPlaying, duration > 0, position >= duration - 0.05 else { return }
    halt()
    startTime = 0
    onEnd?()
  }

  /// Back to the start, stopped.
  public func stop() {
    halt()
    startTime = 0
  }

  public func seek(to seconds: Double) {
    let target = min(max(0, seconds), duration)
    if isPlaying {
      halt()
      start(from: target)
    } else {
      startTime = target
    }
  }

  private func halt() {
    generation += 1
    for player in players { player.stop() }
    clickPlayer.stop()
    isPlaying = false
  }

  private func start(from seconds: Double) {
    generation += 1
    startTime = seconds
    for i in players.indices { schedule(i, from: seconds) }
    scheduleClicks(from: seconds)
    // One start moment for all, far enough ahead that every player is ready by then: each has read its first audio
    // (prepare) before the moment is chosen, so starting them one by one is quick. A moment already past would leave a
    // player behind the others for the whole song.
    for (i, player) in players.enumerated() where files[i] != nil { player.prepare(withFrameCount: 8192) }
    let when: AVAudioTime? = engine.isInManualRenderingMode ? nil : AVAudioTime(hostTime: mach_absolute_time() + AVAudioTime.hostTime(forSeconds: 0.25))
    for (i, player) in players.enumerated() where files[i] != nil { player.play(at: when) }
    clickPlayer.play(at: when)
    isPlaying = true
  }

  /// A moment ahead on the players' own timeline (sample time, not the wall clock), and the song time they reach then.
  private func joinPoint(lead seconds: Double = 0.3) -> (at: AVAudioTime, song: Double)? {
    guard let clock, let now = clock.lastRenderTime, now.isSampleTimeValid else { return nil }
    let at = AVAudioTime(sampleTime: now.sampleTime + AVAudioFramePosition(seconds * now.sampleRate), atRate: now.sampleRate)
    guard let playerTime = clock.playerTime(forNodeTime: at) else { return nil }
    return (at, startTime + Double(playerTime.sampleTime) / clockRate)
  }

  private func schedule(_ index: Int, from seconds: Double) {
    guard let file = files[index] else { return }
    let rate = file.processingFormat.sampleRate
    let first = AVAudioFramePosition(seconds * rate)
    guard first < file.length else { return }
    let count = AVAudioFrameCount(file.length - first)
    let generation = generation
    let isClock = players[index] === clock
    players[index].scheduleSegment(file, startingFrame: first, frameCount: count, at: nil, completionCallbackType: .dataPlayedBack) { [weak self] _ in
      guard isClock else { return }
      Task { @MainActor in
        guard let self, self.generation == generation else { return }
        self.checkEnd()
      }
    }
  }

  // MARK: Mix, key, tempo

  public func setMix(_ state: MixState, for index: Int) {
    guard mix.indices.contains(index) else { return }
    mix[index] = state
    applyMix()
  }

  /// What each stem's volume is now (0 = silent), by the mix rules.
  public private(set) var gains: [Float] = []

  private func applyMix() {
    let result = Mix.compute(layout, mix, loaded: files.map { $0 != nil })
    gains = result.gains
    needed = result.need
    warm = result.warm
    for (player, gain) in zip(players, result.gains) { player.volume = gain }
  }

  /// The whole song, stems and click, louder or softer (0...1).
  public var masterVolume: Float {
    get { engine.mainMixerNode.outputVolume }
    set { engine.mainMixerNode.outputVolume = min(1, max(0, newValue)) }
  }

  /// Semitones from the recording's key.
  public func setKey(_ semitones: Int) {
    key = min(Self.keyRange.upperBound, max(Self.keyRange.lowerBound, semitones))
    timePitch.pitch = Float(key * 100)
    updateBypass()
  }

  /// A rate of the recording's tempo (1.1 = 10 % faster). The pitch stays.
  public func setTempo(_ rate: Double) {
    tempo = min(Self.tempoRange.upperBound, max(Self.tempoRange.lowerBound, rate))
    timePitch.rate = Float(tempo)
    updateBypass()
  }

  private func updateBypass() {
    timePitch.bypass = key == 0 && abs(tempo - 1) < 0.0001
  }

  // MARK: Click
  /// Replaces the click track (a preview of beats not saved yet); while playing, the clicks start again from the position.
  public func setBeats(_ beats: [ClickBeat]) {
    self.beats = beats.sorted { $0.time < $1.time }
    if isPlaying { seek(to: position) }
  }

  /// The click on or off, and its volume (0...1). From the next beat.
  public func setClick(on: Bool, volume: Float? = nil) {
    clickOn = on
    if let volume { clickVolume = min(1, max(0, volume)) }
    clickPlayer.volume = on ? clickVolume : 0
  }

  private func prepareClick() {
    let format = bus.outputFormat(forBus: 0)
    let rate = format.sampleRate > 0 ? format.sampleRate : 44_100
    guard let clickFormat = AVAudioFormat(standardFormatWithSampleRate: rate, channels: 2) else { return }
    if clickPlayer.outputFormat(forBus: 0) != clickFormat {
      engine.disconnectNodeOutput(clickPlayer)
      engine.connect(clickPlayer, to: bus, format: clickFormat)
    }
    clickSounds = (Self.tone(clickFormat, hertz: 1_760, seconds: 0.03), Self.tone(clickFormat, hertz: 1_320, seconds: 0.03))
    clickPlayer.volume = clickOn ? clickVolume : 0
  }

  /// A short tone that fades out: one click.
  static func tone(_ format: AVAudioFormat, hertz: Double, seconds: Double) -> AVAudioPCMBuffer {
    let frames = AVAudioFrameCount(seconds * format.sampleRate)
    let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames)!
    buffer.frameLength = frames
    for channel in 0..<Int(format.channelCount) {
      let data = buffer.floatChannelData![channel]
      for n in 0..<Int(frames) {
        let t = Double(n) / format.sampleRate
        data[n] = Float(sin(2 * .pi * hertz * t) * (1 - t / seconds) * 0.6)
      }
    }
    return buffer
  }

  private func scheduleClicks(from seconds: Double) {
    guard let clickSounds else { return }
    let rate = clickSounds.beat.format.sampleRate
    for beat in beats where beat.time >= seconds {
      let at = AVAudioTime(sampleTime: AVAudioFramePosition((beat.time - seconds) * rate), atRate: rate)
      clickPlayer.scheduleBuffer(beat.downbeat ? clickSounds.accent : clickSounds.beat, at: at, options: [], completionHandler: nil)
    }
  }
}
