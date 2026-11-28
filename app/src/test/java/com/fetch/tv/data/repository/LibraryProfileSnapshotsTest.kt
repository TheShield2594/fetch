package com.fetch.tv.data.repository

import com.fetch.tv.domain.model.LibraryEntry
import com.fetch.tv.domain.model.LibrarySnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The library joins two per-profile sources that switch profile independently (#905): a list
 * must never hold one profile's saved titles beside another profile's lists.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryProfileSnapshotsTest {

    @Test
    fun `while only one source has switched profile nothing is emitted`() = runTest(UnconfinedTestDispatcher()) {
        var active = 1
        val saved = MutableStateFlow(1 to listOf("a-western"))
        val lists = MutableStateFlow(1 to listOf("a-drama"))
        val seen = mutableListOf<LibrarySnapshot>()
        val job = launch { snapshots(saved, lists) { active }.toList(seen) }

        active = 2
        // The lists switch first: profile 1's saved titles are still the other half.
        lists.value = 2 to listOf("b-comedy")
        assertEquals(listOf(1), seen.map { it.profileId })

        saved.value = 2 to listOf("b-western")
        job.cancel()

        assertEquals(
            listOf(
                LibrarySnapshot(1, listOf(entry("a-western"), entry("a-drama"))),
                LibrarySnapshot(2, listOf(entry("b-western"), entry("b-comedy")))
            ),
            seen
        )
    }

    @Test
    fun `sources that agree on a profile that is no longer active are not emitted`() = runTest(UnconfinedTestDispatcher()) {
        var active = 2
        val saved = MutableStateFlow(1 to listOf("a-western"))
        val lists = MutableStateFlow(1 to emptyList<String>())
        val seen = mutableListOf<LibrarySnapshot>()
        val job = launch { snapshots(saved, lists) { active }.toList(seen) }

        assertEquals(emptyList<LibrarySnapshot>(), seen)

        saved.value = 2 to emptyList()
        lists.value = 2 to emptyList()
        job.cancel()

        // An empty library is still the profile's library: it is emitted, with its profile.
        assertEquals(listOf(LibrarySnapshot(2, emptyList())), seen)
    }

    private fun snapshots(
        saved: MutableStateFlow<Pair<Int, List<String>>>,
        lists: MutableStateFlow<Pair<Int, List<String>>>,
        active: () -> Int
    ) = profileSnapshots(saved, lists, active) { a, b -> (a + b).map(::entry) }

    private fun entry(id: String) = LibraryEntry(
        id = id, type = "movie", name = id, poster = null, background = null, logo = null,
        description = null, releaseInfo = null, imdbRating = null, genres = emptyList(),
        addonBaseUrl = null, listKeys = emptySet()
    )
}
