package com.fetch.tv.data.website.device

import com.fetch.tv.data.website.api.WebsiteHomeRow
import kotlin.test.Test
import kotlin.test.assertEquals

class DeviceHomeRowsTest {

    @Test
    fun keysAreEncodedLikeTheWebsites() {
        assertEquals("addon:com.linvo.cinemeta:movie:top", DeviceHomeRows.addonRowKey("com.linvo.cinemeta", "movie", "top"))
        assertEquals("addon:a%3Ab:tv:caf%C3%A9%20%2F%20x", DeviceHomeRows.addonRowKey("a:b", "tv", "café / x"))
        assertEquals("collection:my%20folder", DeviceHomeRows.collectionRowKey("my folder"))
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

    @Test
    fun placedListsTheHiddenRowsTooWhereTheLayoutPutsThem() {
        val rows = listOf("one", "two", "three", "new")
        val key = { row: String -> DeviceHomeRows.addonRowKey("a", "movie", row) }
        val layout = DeviceHomeLayout(
            rows = listOf(
                WebsiteHomeRow(key("three"), title = "Third first"),
                WebsiteHomeRow(key("two"), hidden = true),
                WebsiteHomeRow(key("one"))
            )
        )
        assertEquals(
            listOf(
                DeviceHomeRows.Placed("three", "Third first", false),
                DeviceHomeRows.Placed("two", null, true),
                DeviceHomeRows.Placed("one", null, false),
                DeviceHomeRows.Placed("new", null, false)
            ),
            DeviceHomeRows.placed(rows, key, layout)
        )
        assertEquals(
            listOf("one", "two", "three", "new"),
            DeviceHomeRows.placed(rows, key, layout, followAddonsOrder = true).map { it.row }
        )
        assertEquals(rows.map { DeviceHomeRows.Placed(it, null, false) }, DeviceHomeRows.placed(rows, key, DeviceHomeLayout()))
        assertEquals(true, DeviceHomeRows.isHidden(layout, key("two")))
        assertEquals(false, DeviceHomeRows.isHidden(layout, key("one")))
        assertEquals(false, DeviceHomeRows.isHidden(layout, key("new")))
    }

    @Test
    fun hidingARowKeepsTheRestOfTheLayoutAndNamesTheRowsShownHereThatItLacks() {
        val layout = listOf(
            WebsiteHomeRow("continue-watching", source = "builtin", defaultTitle = "Continue Watching"),
            WebsiteHomeRow("addon:a:movie:one", title = "Popular", defaultTitle = "Popular"),
            WebsiteHomeRow("addon:a:movie:two", title = " Mine ", defaultTitle = "Two"),
            WebsiteHomeRow("collection:x", hidden = true)
        )
        val edited = DeviceHomeRows.withShown(
            layout, "addon:a:movie:new", shown = false,
            shownHere = listOf("addon:a:movie:one", "addon:a:movie:early", "addon:a:movie:two", "addon:a:movie:new")
        )
        assertEquals(
            listOf(
                WebsiteHomeRow("continue-watching"),
                WebsiteHomeRow("addon:a:movie:one"),
                WebsiteHomeRow("addon:a:movie:two", title = "Mine"),
                WebsiteHomeRow("collection:x", hidden = true),
                WebsiteHomeRow("addon:a:movie:early"),
                WebsiteHomeRow("addon:a:movie:new", hidden = true)
            ),
            edited
        )
        // Shown again: only its hiding changes.
        assertEquals(
            edited.map { if (it.key == "collection:x") it.copy(hidden = false) else it },
            DeviceHomeRows.withShown(edited, "collection:x", shown = true, shownHere = emptyList())
        )
    }
}
