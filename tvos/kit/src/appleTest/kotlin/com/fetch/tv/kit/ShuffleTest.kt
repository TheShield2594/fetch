package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Shuffle on a show's page, as the Android TV's: offered by the profile's synced Layout setting,
 * a pick from the episodes not watched yet or from all, and the choice kept per show.
 */
class ShuffleTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["meta"],"types":["series"],"idPrefixes":["tt"],"catalogs":[]}"""
    private val meta = """{"meta":{"id":"tt9","type":"series","name":"The Show","videos":[
        {"id":"tt9:1:1","title":"Pilot","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z"},
        {"id":"tt9:1:2","title":"Two","season":1,"episode":2,"released":"2020-01-08T00:00:00.000Z"},
        {"id":"tt9:1:3","title":"Three","season":1,"episode":3,"released":"2020-01-15T00:00:00.000Z"}]}}"""

    private class Website(val settings: String) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return when (val path = request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"}]}""")
                "/profiles/p1/addons" -> HttpResponse(200, """{"addons":[{"manifestUrl":"https://addon.example/manifest.json"}],"updatedAt":"x","version":2}""")
                "/profiles/p1/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/profiles/p1/settings/tv" -> HttpResponse(200, settings)
                "/profiles/p1/provider-keys" -> HttpResponse(200, """{"keys":{},"readable":true,"version":0}""")
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, """{"error":"$path"}""")
            }
        }
    }

    private fun settings(shuffle: Boolean) =
        """{"settings":{"features":{"layout_settings":{"random_episode_enabled":{"type":"boolean","value":$shuffle}}}},"version":1}"""

    private fun kit(scope: TestScope, website: Website, paired: Boolean = true, now: (() -> Long)? = null): FetchKit {
        val secrets = MemorySecrets()
        if (paired) secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val addons = AddonClient(AddonTransport { url -> AddonHttpResponse(200, if (url.endsWith("manifest.json")) manifest else meta) })
        val kit = if (now == null) FetchKit(addons, scope, MemoryFiles(), secrets, website, "Apple TV", appVersion = "test")
        else FetchKit(addons, scope, MemoryFiles(), secrets, website, "Apple TV", appVersion = "test", now = now)
        if (paired) kit.sync("test") { _, error -> assertNull(error) } else kit.install("https://addon.example/manifest.json") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        if (paired) kit.loadAddons { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        kit.meta("series", "tt9") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        return kit
    }

    private fun pick(scope: TestScope, kit: FetchKit, includeWatched: Boolean, again: Boolean): ShufflePick {
        var result: ShufflePick? = null
        kit.shufflePick("series", "tt9", includeWatched, again) { value, error -> assertNull(error); result = value }
        scope.testScheduler.advanceUntilIdle()
        return result!!
    }

    @Test
    fun `shuffle is offered only when the profile's Layout setting turns it on`() {
        val scope = TestScope()
        assertTrue(kit(scope, Website(settings(shuffle = true))).shuffleAvailable)
        assertFalse(kit(scope, Website(settings(shuffle = false))).shuffleAvailable)
        assertFalse(kit(scope, Website("""{"settings":{},"version":0}""")).shuffleAvailable)

        val unpaired = kit(scope, Website(settings(shuffle = true)), paired = false)
        assertFalse(unpaired.shuffleAvailable)
        // Saved, but not offered: off.
        unpaired.setShuffle("tt9", enabled = true, includeWatched = false)
        assertFalse(unpaired.shuffleSettings("tt9").enabled)
    }

    @Test
    fun `unwatched episodes only - unless all are asked for`() {
        val scope = TestScope()
        var clock = 1_000_000L
        val kit = kit(scope, Website(settings(shuffle = true)), now = { clock })
        kit.setWatched("tt9", listOf("tt9:1:1", "tt9:1:2"), watched = true)

        val unwatched = pick(scope, kit, includeWatched = false, again = false)
        assertEquals("tt9:1:3", unwatched.episode!!.id)
        assertEquals("Three", unwatched.episode!!.title)
        assertFalse(unwatched.episode!!.watched)
        assertEquals(1, unwatched.unwatched)
        assertEquals(3, unwatched.all)

        kit.setWatched("tt9", listOf("tt9:1:3"), watched = true)
        assertNull(pick(scope, kit, includeWatched = false, again = false).episode)
        assertTrue(pick(scope, kit, includeWatched = true, again = false).episode != null)
    }

    @Test
    fun `a pick is kept until another is asked for - which is never the same episode`() {
        val scope = TestScope()
        val kit = kit(scope, Website(settings(shuffle = true)))
        val first = pick(scope, kit, includeWatched = true, again = false).episode!!.id
        assertEquals(first, pick(scope, kit, includeWatched = true, again = false).episode!!.id)
        val second = pick(scope, kit, includeWatched = true, again = true).episode!!.id
        assertNotEquals(first, second)
        val third = pick(scope, kit, includeWatched = true, again = true).episode!!.id
        // Every episode once before any comes round again.
        assertEquals(setOf("tt9:1:1", "tt9:1:2", "tt9:1:3"), setOf(first, second, third))
    }

    @Test
    fun `shuffle is kept per show until stopped`() {
        val scope = TestScope()
        val kit = kit(scope, Website(settings(shuffle = true)))
        assertFalse(kit.shuffleSettings("tt9").enabled)

        kit.setShuffle("tt9", enabled = true, includeWatched = true)
        assertTrue(kit.shuffleSettings("tt9").enabled)
        assertTrue(kit.shuffleSettings("tt9").includeWatched)
        assertFalse(kit.shuffleSettings("tt8").enabled)

        kit.setShuffle("tt9", enabled = false, includeWatched = true)
        assertFalse(kit.shuffleSettings("tt9").enabled)
    }

    @Test
    fun `Home's card names its own shuffled pick and plays it`() {
        val scope = TestScope()
        val kit = kit(scope, Website(settings(shuffle = true)))
        kit.setShuffle("tt9", enabled = true, includeWatched = false)
        // Finishing the pilot makes episode 2 Next Up; Home shows a pick from the unwatched ones in its place.
        kit.recordProgress("tt9", "tt9:1:1", 1_000, 1_000)

        val card = kit.continueWatching().single()
        assertTrue(card.shuffle)
        assertTrue(card.shufflePick)
        assertTrue(card.videoId in setOf("tt9:1:2", "tt9:1:3"))
        assertFalse(card.upcoming)
        // The same pick for the whole visit.
        assertEquals(card.videoId, kit.continueWatching().single().videoId)
        // Without shuffle, the Next Up episode as before.
        kit.setShuffle("tt9", enabled = false, includeWatched = false)
        val plain = kit.continueWatching().single()
        assertFalse(plain.shufflePick)
        assertEquals("tt9:1:2", plain.videoId)
    }

    @Test
    fun `a caught-up show stays in Continue Watching while it shuffles - until removed`() {
        val scope = TestScope()
        var clock = 1_000_000L
        val kit = kit(scope, Website(settings(shuffle = true)), now = { clock })
        kit.setWatched("tt9", listOf("tt9:1:1", "tt9:1:2"), watched = true)
        // The last episode finished: the show is caught up.
        kit.recordProgress("tt9", "tt9:1:3", 1_000, 1_000)
        assertTrue(kit.continueWatching().isEmpty())

        kit.setShuffle("tt9", enabled = true, includeWatched = true)
        val card = kit.continueWatching().single()
        assertEquals("tt9", card.contentId)
        assertTrue(card.shuffle)
        assertTrue(card.upNext)
        assertTrue(card.shufflePick)

        kit.hideFromContinueWatching("tt9")
        assertTrue(kit.continueWatching().isEmpty())
        // Still shuffling, and back once it is watched again.
        assertTrue(kit.shuffleSettings("tt9").enabled)
        clock += 60_000
        kit.recordProgress("tt9", "tt9:1:3", 1_000, 1_000)
        assertEquals("tt9", kit.continueWatching().single().contentId)
    }
}
