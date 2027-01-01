package dev.jssoriao.worshiphub.kit

/** What the Storage screen says about church songs: which churches keep each song, and the order of the rows. */
object StorageRules {
    /** For each song id, the names of the churches whose saved list holds it, sorted. `lists` maps a church name to its saved song ids. */
    fun churchNames(lists: Map<String, List<String>>): Map<String, List<String>> {
        val out = mutableMapOf<String, MutableSet<String>>()
        for ((name, ids) in lists) for (id in ids) out.getOrPut(id) { sortedSetOf() }.add(name)
        return out.mapValues { it.value.toList() }
    }

    /** Rows A to Z by title; the same title in two churches is ordered by church names. */
    fun <T> order(rows: List<T>, title: (T) -> String, churches: (T) -> List<String>): List<T> =
        rows.sortedWith(compareBy<T, String>(String.CASE_INSENSITIVE_ORDER) { title(it) }.thenBy(String.CASE_INSENSITIVE_ORDER) { churches(it).joinToString() })

    /** The church download total: stems (a stem two songs share once) plus the saved files of church songs. */
    fun used(stemBytes: Long, savedFileBytes: List<Long>): Long = stemBytes + savedFileBytes.sum()

    /** Whether church downloads are over the limit. */
    fun overLimit(used: Long): Boolean = used > StemFiles.LIMIT

    /** What the dock and the player page say for a church song that is not on the phone and cannot be fetched. */
    const val NOT_DOWNLOADED = "This song isn't downloaded yet. Connect once to open it."

    /** A song that failed to open is "not downloaded" (no red error) when it is a church song and the server could not be reached. */
    fun isNotDownloaded(error: Throwable, onDevice: Boolean): Boolean = !onDevice && error.isUnreachable

    /** Whether a song that failed to open is opened again when the network returns: only a church song that was not downloaded. */
    fun reopensOnReturn(notDownloaded: Boolean, onDevice: Boolean): Boolean = notDownloaded && !onDevice

    /**
     * Whether a church song row has anything on the phone to remove (stems or saved files). A row that only names a song of a
     * saved church list has none: it gets no Remove button, and it does not make Remove All appear.
     */
    fun removable(hasStems: Boolean, fileCount: Int, bytes: Long): Boolean = hasStems || fileCount > 0 || bytes > 0
}
