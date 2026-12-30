package dev.jssoriao.worshiphub.kit

/** The first bytes a file of each kind starts with, as text (ASCII only), for tests that need files the importer accepts. */
internal object Audio {
    fun head(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "wav" -> "RIFF....WAVE"
        "flac" -> "fLaC"
        "m4a" -> "....ftyp"
        "mp3" -> "ID3"
        "aac" -> "ID3"
        else -> ""
    }
}
