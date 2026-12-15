package com.fetch.tv.core.addon

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class FollowAddonOrderTest {

    @Test
    fun `addon catalogs keep manifest order and free rows keep their saved place`() {
        val manifest = listOf("a_1", "a_2", "b_1", "b_2")
        val saved = listOf("b_1", "collection_x", "a_1", "watchlist")
        assertEquals(
            listOf("a_1", "a_2", "b_1", "collection_x", "watchlist", "b_2"),
            followAddonOrder(saved, manifest, setOf("collection_x", "watchlist"), listOf("collection_x"))
        )
    }

    @Test
    fun `unsaved trailing keys go last and built-in rows are left to the caller`() {
        val manifest = listOf("a_1", "a_2")
        assertEquals(
            listOf("collection_x", "a_1", "a_2", "collection_y"),
            followAddonOrder(
                savedOrder = listOf("collection_x", "a_1"),
                manifestOrder = manifest,
                freeKeys = setOf("collection_x", "collection_y", "watchlist"),
                trailingKeys = listOf("collection_x", "collection_y")
            )
        )
    }

    @Test
    fun `saved keys outside the manifest and the free rows are dropped`() {
        assertEquals(
            listOf("a_1"),
            followAddonOrder(listOf("gone", "a_1"), listOf("a_1"), emptySet(), emptyList())
        )
    }

    @Test
    fun `matches the loop it replaced on random orders`() {
        val random = Random(815)
        repeat(5_000) {
            val pool = (0 until random.nextInt(1, 10)).map { "k$it" }
            val manifest = pool.filter { random.nextBoolean() }.shuffled(random)
            val free = pool.filter { random.nextInt(3) == 0 }.toSet()
            val saved = List(random.nextInt(0, 12)) { pool.random(random) }.distinct()
            val trailing = pool.filter { it in free && random.nextBoolean() }
            assertEquals(
                previousLoop(saved, manifest, free, trailing),
                followAddonOrder(saved, manifest, free, trailing)
            )
        }
    }

    /** The loop as each of its three call sites had it, before the refactor. */
    private fun previousLoop(
        savedValid: List<String>,
        addonKeys: List<String>,
        freeKeys: Set<String>,
        trailingKeys: Iterable<String>,
    ): List<String> {
        val result = mutableListOf<String>()
        var addonPointer = 0
        for (savedKey in savedValid) {
            if (savedKey in freeKeys) {
                result.add(savedKey)
            } else {
                val targetIdx = addonKeys.indexOf(savedKey)
                if (targetIdx >= 0) {
                    while (addonPointer <= targetIdx) {
                        val ak = addonKeys[addonPointer]
                        if (ak !in result) result.add(ak)
                        addonPointer++
                    }
                }
            }
        }
        while (addonPointer < addonKeys.size) {
            val ak = addonKeys[addonPointer]
            if (ak !in result) result.add(ak)
            addonPointer++
        }
        for (ck in trailingKeys) {
            if (ck !in result) result.add(ck)
        }
        return result
    }
}
