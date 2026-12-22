package com.fetch.tv.core.sync

import com.fetch.tv.data.local.NextUpDismissal
import com.fetch.tv.data.local.removedProgressDismissal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SyncedNextUpDismissalsTest {
    private val dismissal = NextUpDismissal("tt1", season = 2, episode = 3, hadAired = false, dismissedAtMs = 42, title = "Show")

    private fun settings(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun aDismissalIsStoredAsTheAndroidTvStoresIt() {
        val saved = SyncedNextUpDismissals.with(JsonObject(emptyMap()), dismissal)
        assertEquals(
            settings("""{"features":{"trakt_settings":{"dismissed_next_up_keys":{"type":"string_set","value":["tt1\u001f\u001f\u001f2\u001f3\u001f0\u001f42\u001fShow"]}}}}"""),
            saved
        )
        assertEquals(listOf(dismissal), SyncedNextUpDismissals.from(saved).all)
    }

    @Test
    fun oneEntryPerShowAndEveryStoredFormatIsRemoved() {
        val old = settings("""{"features":{"trakt_settings":{"other":{"type":"int","value":1},"dismissed_next_up_keys":{"type":"string_set","value":["tt1","tt1|2|1","tt2"]}}}}""")
        assertEquals(setOf("tt1", "tt2"), SyncedNextUpDismissals.from(SyncedNextUpDismissals.with(old, dismissal)).byContentId.keys)
        assertFalse(SyncedNextUpDismissals.from(SyncedNextUpDismissals.with(old, dismissal)).byContentId.getValue("tt1").isLegacy)
        val without = SyncedNextUpDismissals.without(old, " tt1 ")
        assertEquals(setOf("tt2"), SyncedNextUpDismissals.from(without).byContentId.keys)
        assertTrue("other" in without["features"]!!.jsonObject["trakt_settings"]!!.jsonObject)
        assertSame(old, SyncedNextUpDismissals.without(old, "tt9"))
    }

    @Test
    fun aDismissedEpisodeComesBackWhenItAirsOrALaterOneIsOffered() {
        val shown = SyncedNextUpDismissals.from(SyncedNextUpDismissals.with(JsonObject(emptyMap()), dismissal))
        assertTrue(shown.hides("tt1", null, null, 2, 3, false))
        assertTrue(shown.hides("tt1", null, null, 2, 3, null))
        assertFalse(shown.hides("tt1", null, null, 2, 3, true))
        assertFalse(shown.hides("tt1", null, null, 2, 4, false))
        assertFalse(shown.hides("tt2", null, null, 2, 3, false))
    }

    @Test
    fun editsWaitingForTheWebsiteCountAtOnceAndOutliveOnlyWhatWasSent() {
        val synced = SyncedNextUpDismissals.with(JsonObject(emptyMap()), NextUpDismissal("tt2", season = 1, episode = 1))
        val pending = PendingNextUpDismissals().dismissing(dismissal).restoring("tt2")
        assertEquals(setOf("tt1"), pending.over(SyncedNextUpDismissals.from(synced)).byContentId.keys)
        assertEquals(setOf("tt1"), SyncedNextUpDismissals.from(pending.applyTo(synced)).byContentId.keys)
        assertTrue(pending.after(pending).isEmpty)
        val meanwhile = pending.restoring("tt1")
        assertEquals(mapOf<String, String?>("tt1" to null), meanwhile.after(pending).byContentId)
    }

    @Test
    fun aRemovedPartWatchedEpisodeHidesItsOwnNextUpButAMovieHidesNothing() {
        val removed = removedProgressDismissal("tt1", "series", 1, 4, "Show", 9)!!
        assertTrue(removed.hides(null, null, 1, 4, true))
        assertFalse(removed.hides(null, null, 1, 5, true))
        assertNull(removedProgressDismissal("tt3", "movie", null, null, "Film", 9))
    }
}
