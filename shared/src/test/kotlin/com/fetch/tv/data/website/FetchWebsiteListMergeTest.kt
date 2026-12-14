package com.fetch.tv.data.website

import org.junit.Assert.assertEquals
import org.junit.Test

/** The three-way list merge behind a stale device's addon and Home-row pushes (#1522). */
class FetchWebsiteListMergeTest {

    private data class Entry(val key: String, val on: Boolean = true)

    private fun merge(base: List<Entry>, local: List<Entry>, remote: List<Entry>, keepUnsent: (Entry) -> Boolean = { false }) =
        FetchWebsiteListMerge.merge(
            base, local, remote,
            key = { it.key },
            mergeEntry = { was, ours, theirs -> ours.copy(on = FetchWebsiteListMerge.pick(was?.on, ours.on, theirs.on, was != null)) },
            keepUnsent = keepUnsent
        )

    private fun keys(vararg keys: String) = keys.map { Entry(it) }

    @Test
    fun `an entry added elsewhere stays when this side changed something else`() {
        val result = merge(base = keys("a", "b"), local = listOf(Entry("a", on = false), Entry("b")), remote = keys("a", "b", "c"))

        assertEquals(listOf(Entry("a", on = false), Entry("b"), Entry("c")), result)
    }

    @Test
    fun `an entry removed here goes, and one removed elsewhere stays gone`() {
        assertEquals(keys("b", "c"), merge(base = keys("a", "b"), local = keys("b"), remote = keys("a", "b", "c")))
        assertEquals(keys("a"), merge(base = keys("a", "b"), local = keys("a", "b"), remote = keys("a")))
    }

    @Test
    fun `an entry removed here that is only left unsent stays`() {
        val result = merge(base = keys("a", "b"), local = keys("a"), remote = keys("a", "b"), keepUnsent = { it.key == "b" })

        assertEquals(keys("a", "b"), result)
    }

    @Test
    fun `an entry added here goes in after the one before it here`() {
        assertEquals(keys("a", "new", "b", "c"), merge(base = keys("a", "b"), local = keys("a", "new", "b"), remote = keys("a", "b", "c")))
        assertEquals(keys("new", "a"), merge(base = keys("a"), local = keys("new", "a"), remote = keys("a")))
    }

    @Test
    fun `a field changed elsewhere and not here keeps the other side's value`() {
        val result = merge(base = keys("a"), local = keys("a"), remote = listOf(Entry("a", on = false)))

        assertEquals(listOf(Entry("a", on = false)), result)
    }

    @Test
    fun `the order is the other side's unless this side reordered`() {
        assertEquals(keys("b", "a", "c"), merge(base = keys("a", "b", "c"), local = keys("a", "b", "c"), remote = keys("b", "a", "c")))
        // Reordered here: this side's entries take its order, in the places they hold there.
        assertEquals(
            keys("c", "x", "b", "a"),
            merge(base = keys("a", "b", "c"), local = keys("c", "b", "a"), remote = keys("a", "x", "b", "c"))
        )
    }
}
