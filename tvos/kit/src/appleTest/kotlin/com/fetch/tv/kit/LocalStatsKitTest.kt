package com.fetch.tv.kit

import com.fetch.tv.data.history.FinishedTitle
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.website.device.DeviceAccount
import com.fetch.tv.data.website.device.DeviceProfile
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stats for a profile the Fetch website doesn't have, worked out on this Apple TV (#1637). */
class LocalStatsKitTest {

    @Test
    fun `an unpaired profile's stats come from what this Apple TV keeps`() {
        val scope = TestScope()
        val files = MemoryFiles()
        ProgressStore(files, DeviceProfile.folderOf(DeviceProfile.PRIMARY_SLOT) + DeviceAccount.PROGRESS).save(
            ProgressFile(
                watched = listOf("tt1", "tt2:1:1", "tt2:1:2"),
                finished = listOf(FinishedTitle("tt1", "movie", "One", at = 1_593_561_600_000L))  // 1 July 2020 (UTC): 2020 in every time zone
            )
        )
        val kit = FetchKit(AddonClient(AddonTransport { AddonHttpResponse(404, "") }), scope, files, MemorySecrets(), HttpTransport { error("offline") }, "Apple TV")
        assertFalse(kit.statsFromWebsite)

        var stats: StatsSummary? = null
        kit.stats { result, error -> assertNull(error); stats = result }
        scope.testScheduler.advanceUntilIdle()

        assertFalse(stats!!.fromWebsite)
        assertEquals(1, stats!!.movies)
        assertEquals(2, stats!!.episodes)
        // The episodes' dates aren't kept here.
        assertTrue(stats!!.datesPartial)

        var review: YearReviewSummary? = null
        kit.yearInReview(2020) { result, error -> assertNull(error); review = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(1, review!!.movies)
        assertEquals(0, review!!.episodes)
    }
}
