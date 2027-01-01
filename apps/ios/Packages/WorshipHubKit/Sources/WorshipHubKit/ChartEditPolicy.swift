import Foundation
/// A person's role in a church, as the server names them. The native apps have no role today; this exists so the designed
/// (switched off) church rule below has a type to talk about.
public enum ChurchRole: String, Sendable, CaseIterable { case member, editor, admin, owner }
/// Who may edit a song's chart in the native apps: the one switch for every editor entry.
///
/// Today only a song On This Device is editable. Church songs are read-only in the native apps for every role (the web app
/// keeps editing them). To enable church songs later: call `churchRule(role:)` from `canEdit` for a church song, add a
/// `WorshipHub.saveChart` over the generated client's `saveChart` (PUT chart.pro), and keep the server's permission check as
/// the real gate. None of that exists now: no kit or app code performs that PUT.
public enum ChartEditPolicy {
  /// `role` is ignored on purpose: a church song answers false for every role, and for nil.
  public static func canEdit(_ song: Song, role: ChurchRole?) -> Bool { song.isOnDevice }
  /// DESIGNED, SWITCHED OFF: editors and up may edit a church song's chart. Not called by `canEdit`.
  static func churchRule(role: ChurchRole?) -> Bool { role == .editor || role == .admin || role == .owner }
}
