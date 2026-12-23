package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Card size, the tabs, Experience mode, and a profile's viewing activity and approved titles. */
class ProfilePagesKitTest {

    private fun kit(scope: TestScope, website: HttpTransport? = null, files: MemoryFiles = MemoryFiles()): FetchKit {
        val secrets = MemorySecrets()
        if (website != null) {
            secrets.values["website.session"] = """{"serverUrl":"$API","deviceToken":"dt","deviceName":"Apple TV"}"""
        }
        val kit = FetchKit(
            AddonClient(AddonTransport { AddonHttpResponse(404, "") }), scope, files, secrets, website ?: HttpTransport { error("offline") }, "Apple TV"
        )
        if (website != null) {
            kit.sync("1.0") { _, _ -> }
            scope.testScheduler.advanceUntilIdle()
        }
        return kit
    }

    private fun <T : Any> await(scope: TestScope, call: ((T?, String?) -> Unit) -> FetchRequest): T? {
        var result: T? = null
        call { value, _ -> result = value }
        scope.testScheduler.advanceUntilIdle()
        return result
    }

    @Test
    fun `cards and tabs follow the profile without reloading Home`() {
        val scope = TestScope()
        val kit = kit(scope)
        val usual = kit.layoutSettings()
        assertEquals(1.0, usual.cardScale)
        assertTrue(usual.cardCorners < 0)
        assertTrue(usual.discoverTab && usual.libraryTab)

        val key = kit.layoutKey()
        assertEquals(true, await<Boolean>(scope) { kit.setSyncedChoice("layout_settings", "poster_card_width_dp", "140", it) })
        assertEquals(true, await<Boolean>(scope) { kit.setSyncedChoice("layout_settings", "poster_card_corner_radius_dp", "0", it) })
        assertEquals(true, await<Boolean>(scope) { kit.setSyncedToggle("layout_settings", "sidebar_library_shown", false, it) })
        val changed = kit.layoutSettings()
        assertEquals(140.0 / 126, changed.cardScale)
        assertEquals(0.0, changed.cardCorners)
        assertTrue(changed.discoverTab)
        assertFalse(changed.libraryTab)
        assertEquals(key, kit.layoutKey())
    }

    @Test
    fun `Essential shortens the pages and keeps every value`() {
        val scope = TestScope()
        val kit = kit(scope)
        assertFalse(kit.isEssential())
        assertEquals(true, await<Boolean>(scope) { kit.setSyncedToggle("layout_settings", "poster_labels_enabled", false, it) })
        val all = kit.syncedSettings("home").sumOf { it.rows.size }
        assertEquals(true, await<Boolean>(scope) { kit.setEssential(true, it) })
        assertTrue(kit.isEssential())
        assertTrue(kit.syncedSettings("home").sumOf { it.rows.size } < all)
        assertTrue(kit.syncedSettings("details").isEmpty())
        assertFalse(kit.layoutSettings().posterLabels)
        assertEquals(true, await<Boolean>(scope) { kit.setEssential(false, it) })
        assertEquals(all, kit.syncedSettings("home").sumOf { it.rows.size })
    }

    @Test
    fun `viewing activity reads the website and approvals are offered on the main profile`() {
        val scope = TestScope()
        val website = HttpTransport { request ->
            when (request.url.removePrefix(API).substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(
                    200,
                    """{"profiles":[{"slot":1,"id":"p1","name":"Sam","hasPin":true},
                        {"slot":2,"id":"p2","name":"Kid","parental":{"isKidsProfile":true,"kidsRules":{"approvedTitles":[{"ids":["tt1"],"type":"movie","name":"Film"}]}}},
                        {"slot":3,"id":"p3","name":"Alex"}]}"""
                )
                "/watch/state" -> HttpResponse(200, """{"movies":[{"imdbId":"tt1","watchedAt":"2026-12-01T20:00:00.000Z","name":"Film"}],"episodes":[],"dropped":[]}""")
                "/playback" -> HttpResponse(
                    200,
                    """{"playback":[{"id":"x","type":"episode","imdbId":"tt2","season":1,"episode":2,"progress":40,"pausedAt":"2026-12-02T20:00:00.000Z","name":"Show"}]}"""
                )
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, "{}")
            }
        }
        val kit = kit(scope, website)
        assertTrue(kit.openProfile(3))
        val activity = assertNotNull(await<ViewingActivityResult>(scope) { kit.viewingActivity(2, it) })
        assertEquals("SAVED", activity.change)
        assertEquals(listOf("Show" to 40, "Film" to -1), activity.rows.map { it.title to it.percentWatched })
        assertTrue(activity.rows.first().isEpisode)
        assertFalse(activity.rows.last().isEpisode)

        assertEquals(listOf("Film"), kit.approvedTitlesOf(2).map { it.name })
        assertTrue(kit.approvedTitlesOf(3).isEmpty())
        // Another grown-up's profile: the parent's PIN first, and no approvals from posters.
        assertTrue(kit.profilePagesNeedParentPin())
        assertTrue(kit.titleApprovals("tt1").isEmpty())
    }

    private companion object {
        const val API = "https://fetch.example.com/api"
    }
}
