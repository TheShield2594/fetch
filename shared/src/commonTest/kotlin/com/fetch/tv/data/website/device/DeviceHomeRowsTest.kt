package com.fetch.tv.data.website.device

import com.fetch.tv.data.website.api.WebsiteHomeRow
import kotlin.test.Test
import kotlin.test.assertEquals

class DeviceHomeRowsTest {

    @Test
    fun keysAreEncodedLikeTheWebsites() {
        assertEquals("addon:com.linvo.cinemeta:movie:top", DeviceHomeRows.addonRowKey("com.linvo.cinemeta", "movie", "top"))
        assertEquals("addon:a%3Ab:tv:caf%C3%A9%20%2F%20x", DeviceHomeRows.addonRowKey("a:b", "tv", "café / x"))
    }

    @Test
    fun theLayoutOrdersRenamesAndHidesRowsAndNewRowsFollow() {
        val rows = listOf("one", "two", "three", "new")
        val key = { row: String -> DeviceHomeRows.addonRowKey("a", "movie", row) }
        val layout = DeviceHomeLayout(
            rows = listOf(
                WebsiteHomeRow("collection:x"),
                WebsiteHomeRow(key("three"), title = "Third first"),
                WebsiteHomeRow(key("one")),
                WebsiteHomeRow(key("two"), hidden = true)
            ),
            version = 3
        )
        assertEquals(listOf("three" to "Third first", "one" to null, "new" to null), DeviceHomeRows.arrange(rows, key, layout))
        assertEquals(rows.map { it to null }, DeviceHomeRows.arrange(rows, key, DeviceHomeLayout()))
    }

    @Test
    fun followingTheAddonsOrderKeepsTheRowsOwnOrderAndStillHidesAndRenames() {
        val rows = listOf("one", "two", "three", "new")
        val key = { row: String -> DeviceHomeRows.addonRowKey("a", "movie", row) }
        val layout = DeviceHomeLayout(
            rows = listOf(
                WebsiteHomeRow(key("three"), title = "Third"),
                WebsiteHomeRow(key("one")),
                WebsiteHomeRow(key("two"), hidden = true)
            )
        )
        assertEquals(
            listOf("one" to null, "three" to "Third", "new" to null),
            DeviceHomeRows.arrange(rows, key, layout, followAddonsOrder = true)
        )
    }
}
