package dev.jssoriao.worshiphub.kit

/**
 * Which churches the account menu lists. Up to 4 churches: all of them. From 5: the open one, the 2 used last, and an
 * "All Churches" entry that opens the whole list with a search.
 */
object ChurchMenu {
    const val FULL_LIST_FROM = 5
    private const val RECENT_SHOWN = 2
    private const val RECENT_KEPT = 6

    fun isShort(churches: List<Church>) = churches.size >= FULL_LIST_FROM

    /** The churches in the menu: the open one first (when a church is open), then the ones used last. */
    fun shown(churches: List<Church>, openId: String?, recentIds: List<String>): List<Church> {
        if (!isShort(churches)) return churches
        val open = churches.firstOrNull { it.id == openId }
        val recent = recentIds.asSequence().filter { it != openId }.mapNotNull { id -> churches.firstOrNull { it.id == id } }.distinct().take(RECENT_SHOWN).toList()
        return listOfNotNull(open) + recent
    }

    /** The recent ids after a church was opened: it goes first, each id once, the list stays short. */
    fun remember(recentIds: List<String>, openedId: String): List<String> =
        (listOf(openedId) + recentIds.filter { it != openedId }).take(RECENT_KEPT)

    /** The full list filtered by what was typed (any part of the name, any case). */
    fun search(churches: List<Church>, words: String): List<Church> {
        val w = words.trim()
        return if (w.isEmpty()) churches else churches.filter { it.name.contains(w, ignoreCase = true) }
    }
}
