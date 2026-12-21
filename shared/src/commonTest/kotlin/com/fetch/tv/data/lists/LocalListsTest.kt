package com.fetch.tv.data.lists

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalListsTest {

    private val film = LocalListItem("tt1", "movie", "A Film", "https://img/1.jpg")

    @Test
    fun createEditMoveAndDeleteKeepTheOrderShown() {
        var lists = LocalLists.create(emptyList(), "a", "  Weekend  ", " ", 10)
        lists = LocalLists.create(lists, "b", "Later", "For later", 20)
        assertEquals(listOf("Weekend", "Later"), lists.map { it.name })
        assertNull(lists[0].description)
        assertEquals("For later", lists[1].description)

        lists = LocalLists.update(lists, "a", "Sunday", "Lazy", 30)
        assertEquals("Sunday", lists[0].name)
        assertEquals(30, lists[0].updatedAt)

        lists = LocalLists.move(lists, "b", up = true)
        assertEquals(listOf("b", "a"), lists.map { it.id })
        assertEquals(lists, LocalLists.move(lists, "b", up = true))

        lists = LocalLists.delete(lists, "b")
        assertEquals(listOf("a"), lists.map { it.id })
        assertFailsWith<IllegalArgumentException> { LocalLists.delete(lists, "b") }
        assertFailsWith<IllegalArgumentException> { LocalLists.create(lists, "c", "   ", null, 1) }
    }

    @Test
    fun membershipAddsOnceAndRemoves() {
        var lists = LocalLists.create(LocalLists.create(emptyList(), "a", "A", null, 1), "b", "B", null, 1)
        lists = LocalLists.applyMembership(lists, film, mapOf("a" to true), 50)
        lists = LocalLists.applyMembership(lists, film, mapOf("a" to true), 60)
        assertEquals(1, lists[0].items.size)
        assertEquals(50, lists[0].items.single().addedAt)
        assertEquals(mapOf("a" to true, "b" to false), LocalLists.membership(lists, "tt1", "movie"))

        lists = LocalLists.applyMembership(lists, film, mapOf("a" to false, "b" to true), 70)
        assertEquals(mapOf("a" to false, "b" to true), LocalLists.membership(lists, "tt1", "movie"))
    }

    @Test
    fun readsTheAndroidTvsFileAndDropsWhatCantBeUsed() {
        val android = """[{"id":"x","name":"","kind":"custom","createdAt":1,"updatedAt":2,
            "items":[{"id":"tt1","type":"movie","name":"A Film","poster":null,"posterShape":"POSTER","genres":[],"addedAt":5},
                     {"id":"tt1","type":"movie","name":"Again","posterShape":"POSTER","genres":[]}]},
            {"id":"x","name":"Duplicate"}]"""
        val lists = LocalLists.decode(android)
        assertEquals(1, lists.size)
        assertEquals("x", lists[0].name)
        assertEquals(1, lists[0].items.size)
        assertEquals(lists, LocalLists.decode(LocalLists.encode(lists)))
        assertTrue(LocalLists.decode("not json").isEmpty())
        assertEquals("x", localListIdFromKey(localListKey("x")))
    }
}
