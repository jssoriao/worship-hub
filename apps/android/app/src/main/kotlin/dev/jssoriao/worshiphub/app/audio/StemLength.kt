package dev.jssoriao.worshiphub.app.audio

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File

/** The length of a stem, as the system's readers report it: used to leave out beats that fall after the end of the song. */
object StemLength {
    /** Seconds, or null when the file can't be read or says no length. */
    fun seconds(file: File): Double? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            val format = extractor.getTrackFormat(track)
            if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0 else null
        } catch (_: Exception) {
            null
        } finally {
            quietly { extractor.release() }
        }
    }
}
