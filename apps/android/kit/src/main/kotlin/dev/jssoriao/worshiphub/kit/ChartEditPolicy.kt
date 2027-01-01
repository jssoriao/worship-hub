package dev.jssoriao.worshiphub.kit

/**
 * Who may edit a song in the app. The one switch every editor entry asks (About sheet, the empty song page, the editor
 * route, the save): editing exists only for songs on this device. Songs of a church are read-only in the native apps for
 * every role (no chart, key, title, beat or chords edit, no `PUT chart.pro`); the web app keeps editing them.
 *
 * The church path (a church song, for a person the server lets edit: editors and up) stays designed behind [CHURCH_EDITING]
 * and switched off: with it off nothing asks the server whether the person may edit and nothing sends a chart.
 */
object ChartEditPolicy {
    /** Church songs are read-only in the apps (John, Jan 2027). Switching this on is the only change the church path needs. */
    const val CHURCH_EDITING = false

    /** `churchPermission`: the server said the person may edit charts in the church on screen (never a role name). */
    @Suppress("SimplifyBooleanWithConstants", "KotlinConstantConditions")
    fun canEdit(song: Song, churchPermission: Boolean): Boolean = song.isOnDevice || (CHURCH_EDITING && churchPermission)
}
