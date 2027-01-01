package dev.jssoriao.worshiphub.kit

import java.io.File

/** What a scan found before anything is copied: "12 stems in 3 groups, 842 MB" (`bytes` is what the source says; unknown sizes count 0). */
data class ImportSummary(
    val stems: Int,
    val groups: Int,
    val bytes: Long,
    val skipped: Int,
    /** the scan found a chart beside the stems */
    val chart: Boolean = false,
    /** the beat file found beside the stems and what it gave (trimmed by its own `audio.durationSeconds` when it has one) */
    val beat: dev.jssoriao.worshiphub.music.BeatFileResult? = null,
    /** the chords file found beside the stems and what it gave (spelled by the key file if there is one) */
    val chords: dev.jssoriao.worshiphub.music.ChordsFileResult? = null,
    /** a beat or chords file that was recognised but refused, as "name: reason. The song was added without it." */
    val warnings: List<String> = emptyList(),
)

/** What an import accepts: limits, safe file names, and the check that a file is what its extension says. Pure. The numbers are the same as on iOS. */
object ImportRules {
    const val MAX_STEMS = 64
    const val MAX_FILE_BYTES = 2_000_000_000L
    const val MAX_TOTAL_BYTES = 8_000_000_000L
    /** the largest zip file read at all (compressed size) */
    const val MAX_ZIP_BYTES = 4_000_000_000L
    const val MAX_ZIP_ENTRIES = 5000
    const val MAX_NAME = 120

    /** free space that must stay on the device after an import */
    const val MIN_FREE_MARGIN = 1_000_000_000L

    /** The limits one import runs under (the defaults; tests pass small ones). */
    data class Limits(
        val maxStems: Int = MAX_STEMS,
        val maxFileBytes: Long = MAX_FILE_BYTES,
        val maxTotalBytes: Long = MAX_TOTAL_BYTES,
        val maxZipEntries: Int = MAX_ZIP_ENTRIES,
        val freeMargin: Long = MIN_FREE_MARGIN,
        val maxZipBytes: Long = MAX_ZIP_BYTES,
        /** free bytes where `file` is (tests make it small or unknown) */
        val freeSpace: (File) -> Long = { ImportBudget.nearestExisting(it).usableSpace },
    ) {
        fun budget(where: File) = ImportBudget(maxTotalBytes, freeMargin, where) { freeSpace(where) }
    }

    private val UNSAFE = Regex("""[\u0000-\u001F\u007F<>:"|?*]""")

    /**
     * A name safe to use as a file or folder name: the last part after `/` or `\`, unsafe characters turned into `_`, no
     * trailing dots or spaces, at most 120 characters (the extension is kept). Null when nothing usable is left.
     */
    fun cleanName(raw: String): String? {
        val last = raw.substringAfterLast('/').substringAfterLast('\\')
        val name = UNSAFE.replace(last, "_").trimEnd('.', ' ')
        if (name.isEmpty() || name.all { it == '.' }) return null
        if (name.length <= MAX_NAME) return name
        val dot = name.lastIndexOf('.')
        val extension = if (dot > 0 && name.length - dot <= 10) name.substring(dot) else ""
        return name.substring(0, MAX_NAME - extension.length).trimEnd('.', ' ') + extension
    }

    /** `name` if no name in `taken` matches it (ignoring case), else `name 2.mp3`, `name 3.mp3`, ... */
    fun uniqueName(name: String, taken: Collection<String>): String {
        val lower = taken.mapTo(HashSet()) { it.lowercase() }
        if (name.lowercase() !in lower) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var n = 2
        while ("$base $n$extension".lowercase() in lower) n++
        return "$base $n$extension"
    }

    /** Whether the first bytes of a file fit its extension (`wav`, `mp3`, `m4a`, `aac`, `flac`). */
    fun looksLike(ext: String, head: ByteArray): Boolean {
        fun at(i: Int, text: String) = head.size >= i + text.length && text.indices.all { head[i + it].toInt() == text[it].code }
        fun b(i: Int) = if (i < head.size) head[i].toInt() and 0xFF else -1
        val id3 = at(0, "ID3")
        // an MPEG audio frame starts with 11 set bits; the layer bits are 00 for AAC (ADTS) and not for MP3
        val frame = b(0) == 0xFF && b(1) >= 0 && (b(1) and 0xE0) == 0xE0
        val layer = (b(1) shr 1) and 3
        return when (ext.lowercase()) {
            "wav" -> (at(0, "RIFF") || at(0, "RF64")) && at(8, "WAVE")
            "flac" -> at(0, "fLaC")
            "m4a" -> at(4, "ftyp")
            "mp3" -> id3 || (frame && layer != 0)
            "aac" -> id3 || (frame && layer == 0)
            else -> false
        }
    }
}
