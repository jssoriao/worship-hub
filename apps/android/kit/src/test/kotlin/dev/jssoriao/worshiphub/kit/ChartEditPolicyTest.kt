package dev.jssoriao.worshiphub.kit

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Church songs are read-only in the native apps, whatever the server says about the person. */
class ChartEditPolicyTest {
    private fun song(id: String) = Song(id, "A Song", null, null, null, null, true)

    @Test
    fun aDeviceSongIsEditable() {
        val id = DeviceLibrary.ID_PREFIX + "0123456789abcdefghijklmn"
        assertTrue(ChartEditPolicy.canEdit(song(id), churchPermission = false))
        assertTrue(ChartEditPolicy.canEdit(song(id), churchPermission = true))
    }

    @Test
    fun aChurchSongIsNeverEditableWhateverThePermission() {
        val church = song("song_0123456789abcdefghijklmn")
        assertFalse(ChartEditPolicy.canEdit(church, churchPermission = false))
        assertFalse(ChartEditPolicy.canEdit(church, churchPermission = true))
    }

    @Test
    fun churchEditingIsSwitchedOff() {
        assertFalse(ChartEditPolicy.CHURCH_EDITING)
    }
}
