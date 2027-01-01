package dev.jssoriao.worshiphub.kit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChurchMenuTest {
    private fun churches(n: Int) = (1..n).map { Church("org_$it", "Church $it", "c$it") }

    @Test
    fun fewChurchesAreAllListed() {
        val list = churches(4)
        assertFalse(ChurchMenu.isShort(list))
        assertEquals(list, ChurchMenu.shown(list, "org_2", listOf("org_3")))
    }

    @Test
    fun fromFiveTheMenuHoldsTheOpenOneAndTheTwoUsedLast() {
        val list = churches(6)
        assertTrue(ChurchMenu.isShort(list))
        val ids = ChurchMenu.shown(list, "org_4", listOf("org_4", "org_2", "org_6", "org_1")).map { it.id }
        assertEquals(listOf("org_4", "org_2", "org_6"), ids)
    }

    @Test
    fun aForgottenChurchInTheRecentListIsSkipped() {
        val ids = ChurchMenu.shown(churches(5), "org_1", listOf("org_gone", "org_3")).map { it.id }
        assertEquals(listOf("org_1", "org_3"), ids)
    }

    @Test
    fun onTheDeviceNoChurchIsOpenAndOnlyRecentsShow() {
        val ids = ChurchMenu.shown(churches(5), null, listOf("org_5", "org_2", "org_1")).map { it.id }
        assertEquals(listOf("org_5", "org_2"), ids)
    }

    @Test
    fun rememberPutsTheOpenedChurchFirstOnce() {
        assertEquals(listOf("b", "a", "c"), ChurchMenu.remember(listOf("a", "b", "c"), "b"))
        assertEquals(6, ChurchMenu.remember(listOf("1", "2", "3", "4", "5", "6"), "7").size)
    }

    @Test
    fun searchMatchesPartOfTheNameInAnyCase() {
        val list = churches(12)
        assertEquals(listOf("Church 12"), ChurchMenu.search(list, " church 12 ").map { it.name })
        assertEquals(list, ChurchMenu.search(list, "  "))
    }
}
