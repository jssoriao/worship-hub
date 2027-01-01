import Testing
@testable import WorshipHubKit
private let deviceId = "dev_" + String(repeating: "a1", count: 12)
private let churchId = "song_" + String(repeating: "b2", count: 12)
@Suite struct ChartEditPolicyTests {
  @Test func aDeviceSongIsEditableForEveryone() {
    let song = Song(id: deviceId, title: "Made Up")
    #expect(ChartEditPolicy.canEdit(song, role: nil))
    for role in ChurchRole.allCases { #expect(ChartEditPolicy.canEdit(song, role: role), "\(role)") }
  }
  @Test func aChurchSongIsNotEditableForAnyRole() {
    let song = Song(id: churchId, title: "Made Up")
    #expect(!ChartEditPolicy.canEdit(song, role: nil))
    for role in ChurchRole.allCases { #expect(!ChartEditPolicy.canEdit(song, role: role), "\(role)") }
  }
  @Test func theDesignedChurchRuleIsCorrectButNotWired() {
    #expect(ChartEditPolicy.churchRule(role: .editor) && ChartEditPolicy.churchRule(role: .admin) && ChartEditPolicy.churchRule(role: .owner))
    #expect(!ChartEditPolicy.churchRule(role: .member) && !ChartEditPolicy.churchRule(role: nil))
    #expect(!ChartEditPolicy.canEdit(Song(id: churchId, title: "X"), role: .owner))
  }
  @Test func stemsDoNotMakeAChurchSongEditable() {
    let song = Song(id: churchId, title: "Made Up", key: "G", bpm: 90, meter: 4, hasStems: true)
    for role in ChurchRole.allCases { #expect(!ChartEditPolicy.canEdit(song, role: role)) }
  }
}
