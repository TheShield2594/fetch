package com.fetch.tv.core.tracking

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** A play a tracker didn't take is kept and sent again, not dropped (#619). */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class ScrobbleOutboxTest {

    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("scrobble_outbox_test", Context.MODE_PRIVATE)

    private val episode = TrackingMediaReference(
        kind = TrackingMediaKind.SHOW,
        title = "A show",
        year = 2024,
        ids = TrackingExternalIds(imdb = "tt0000001", tmdb = 42L, trakt = 7L),
        episode = TrackingEpisode(season = 2, number = 5, title = "The one", tmdbId = 99L),
        catalog = TrackingCatalogReference("tt0000001", "series", "tt0000001:2:5"),
        posterUrl = "https://img.example/p.jpg"
    )
    private val watched = TrackingScrobbleEvent(episode, progressPercent = 95.0, profileId = 2)

    private var now = 1_700_000_000_000L

    private class Provider(
        id: TrackingProviderId,
        signedIn: Boolean,
        override val scrobbler: TrackingScrobbler? = null
    ) : TrackingProvider {
        override val descriptor = TrackingProviderDescriptor(id, id.name, setOf(TrackingCapability.SCROBBLE))
        val auth = MutableStateFlow(signedIn)
        override val isAuthenticated: StateFlow<Boolean> = auth
    }

    private var activeProfile: Int? = 2

    /** Like the real Trakt, Simkl and MDBList writers: another profile's mark is skipped, with no error. */
    private inner class Writer(
        override val providerId: TrackingProviderId,
        override val actsForAnyProfile: Boolean = false
    ) : TrackingHistoryWriter {
        var fail = true
        val added = mutableListOf<Pair<Int, TrackingHistoryItem>>()
        /** Runs at the start of [addToHistory], to switch profile while a replay is under way. */
        var onCall: () -> Unit = {}

        override suspend fun addToHistory(profileId: Int, items: Collection<TrackingHistoryItem>): TrackingMutationResult {
            onCall()
            if (!actsForAnyProfile && profileId != activeProfile) return TrackingMutationResult(0)
            if (fail) throw IOException("offline")
            items.forEach { added += profileId to it }
            return TrackingMutationResult(items.size)
        }

        val removed = mutableListOf<Pair<Int, TrackingMediaReference>>()
        /** What [holdWhileQueued] was asked to keep on screen: (profile, unmark?, time). */
        val holds = mutableListOf<Triple<Int, Boolean, Long>>()

        override suspend fun removeFromHistory(profileId: Int, items: Collection<TrackingMediaReference>): TrackingMutationResult {
            if (!actsForAnyProfile && profileId != activeProfile) return TrackingMutationResult(0)
            if (fail) throw IOException("offline")
            items.forEach { removed += profileId to it }
            return TrackingMutationResult(items.size)
        }

        override fun holdWhileQueued(profileId: Int, media: TrackingMediaReference, removal: Boolean, atMs: Long) {
            holds += Triple(profileId, removal, atMs)
        }
    }

    private class Scrobbler(override val providerId: TrackingProviderId) : TrackingScrobbler {
        val sent = mutableListOf<Pair<TrackingScrobbleAction, TrackingScrobbleEvent>>()
        override suspend fun scrobble(action: TrackingScrobbleAction, event: TrackingScrobbleEvent) {
            sent += action to event
        }
    }

    private val trakt = Provider(TrackingProviderId.TRAKT, signedIn = true)
    private val website = Provider(TrackingProviderId.FETCH_WEBSITE, signedIn = true)
    private val aniListScrobbler = Scrobbler(TrackingProviderId.ANILIST)
    private val aniList = Provider(TrackingProviderId.ANILIST, signedIn = true, scrobbler = aniListScrobbler)
    private val traktWriter = Writer(TrackingProviderId.TRAKT)
    private val websiteWriter = Writer(TrackingProviderId.FETCH_WEBSITE, actsForAnyProfile = true)

    private fun outbox(drainTriggers: kotlinx.coroutines.flow.Flow<Any?>? = null) = ScrobbleOutbox(
        prefsProvider = { prefs },
        providers = TrackingProviderRegistry(listOf(trakt, website, aniList)),
        historyWriters = TrackingHistoryWriterRegistry(setOf(traktWriter, websiteWriter)),
        activeProfileId = { activeProfile },
        clock = { now },
        drainTriggers = drainTriggers
    )

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
    }

    @Test
    fun `a failed play survives a restart and goes through history with its own time`() = runBlocking {
        outbox().enqueue(TrackingProviderId.TRAKT, watched)
        val watchedAt = now
        now += 60_000

        val afterRestart = outbox()
        assertEquals(listOf(watched), afterRestart.entries().map { it.event })

        afterRestart.drain()
        assertEquals(1, afterRestart.entries().single().attempts)

        traktWriter.fail = false
        afterRestart.drain()

        assertTrue(afterRestart.entries().isEmpty())
        val (profileId, item) = traktWriter.added.single()
        assertEquals(2, profileId)
        assertEquals(episode, item.media)
        assertEquals(watchedAt, item.watchedAtEpochMs)
        assertTrue(item.isReplay)
    }

    @Test
    fun `a burst of drains during an outage counts as one attempt`() = runBlocking {
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.TRAKT, watched)

        repeat(ScrobbleOutbox.MAX_ATTEMPTS + 5) {
            outbox.drain()
            now += 60_000
        }
        assertEquals(1, outbox.entries().single().attempts)

        now += ScrobbleOutbox.ATTEMPT_SPACING_MS
        outbox.drain()
        assertEquals(2, outbox.entries().single().attempts)
    }

    @Test
    fun `a provider with no history writer gets the stop again`() = runBlocking {
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.ANILIST, watched)

        outbox.drain()

        assertEquals(listOf(TrackingScrobbleAction.STOP to watched), aniListScrobbler.sent)
        assertTrue(outbox.entries().isEmpty())
    }

    @Test
    fun `old marks and repeats of the same play are dropped`() = runBlocking {
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.TRAKT, watched)
        outbox.enqueue(TrackingProviderId.TRAKT, watched)
        assertEquals(1, outbox.entries().size)

        now += ScrobbleOutbox.MAX_AGE_MS + 1
        outbox.drain()
        assertTrue(outbox.entries().isEmpty())
        assertTrue(traktWriter.added.isEmpty())
    }

    @Test
    fun `a mark waits while its provider reads as signed out, then goes (#1520)`() = runBlocking {
        traktWriter.fail = false
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.TRAKT, watched)

        // At start-up the sign-in reads as signed out until it has loaded; so does a lapsed sign-in.
        trakt.auth.value = false
        repeat(3) { outbox.drain(); now += ScrobbleOutbox.ATTEMPT_SPACING_MS }
        assertEquals(0, outbox.entries().single().attempts)

        trakt.auth.value = true
        outbox.drain()
        assertTrue(outbox.entries().isEmpty())
        assertEquals(2, traktWriter.added.single().first)
    }

    @Test
    fun `another profile's mark waits until that profile is active (#1520)`() = runBlocking {
        traktWriter.fail = false
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.TRAKT, watched)

        activeProfile = 1
        repeat(3) { outbox.drain(); now += ScrobbleOutbox.ATTEMPT_SPACING_MS }
        assertEquals(0, outbox.entries().single().attempts)
        assertTrue(traktWriter.added.isEmpty())

        activeProfile = null // not read from disk yet
        outbox.drain()
        assertEquals(1, outbox.entries().size)

        activeProfile = 2
        outbox.drain()
        assertTrue(outbox.entries().isEmpty())
        assertEquals(2, traktWriter.added.single().first)
    }

    @Test
    fun `a profile switch during a replay keeps the mark (#1520)`() = runBlocking {
        traktWriter.fail = false
        traktWriter.onCall = { activeProfile = 1 }
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.TRAKT, watched)

        outbox.drain()

        assertEquals(0, outbox.entries().single().attempts)
        assertTrue(traktWriter.added.isEmpty())
    }

    @Test
    fun `a writer that sends as any profile doesn't wait for it to be active`() = runBlocking {
        websiteWriter.fail = false
        activeProfile = 1
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.FETCH_WEBSITE, watched)

        outbox.drain()

        assertTrue(outbox.entries().isEmpty())
        assertEquals(2, websiteWriter.added.single().first)
    }

    @Test
    fun `switching to the mark's profile sends it without waiting for the retry (#1520)`() = runBlocking {
        traktWriter.fail = false
        activeProfile = 1
        val triggers = MutableStateFlow<Any?>(1)
        val outbox = outbox(drainTriggers = triggers)
        outbox.enqueue(TrackingProviderId.TRAKT, watched)
        outbox.drain()
        assertEquals(1, outbox.entries().size)

        activeProfile = 2
        triggers.value = 2

        withTimeout(5_000) { while (outbox.entries().isNotEmpty()) delay(10) }
        assertEquals(2, traktWriter.added.single().first)
    }

    @Test
    fun `the coordinator keeps failed plays only`() = runBlocking {
        val failing = object : TrackingScrobbler {
            override val providerId = TrackingProviderId.TRAKT
            override suspend fun scrobble(action: TrackingScrobbleAction, event: TrackingScrobbleEvent) {
                throw IOException("Trakt is down")
            }
        }
        val provider = Provider(TrackingProviderId.TRAKT, signedIn = true, scrobbler = failing)
        val outbox = ScrobbleOutbox({ prefs }, TrackingProviderRegistry(listOf(provider)), TrackingHistoryWriterRegistry(emptySet()), { 2 }, { now })
        val coordinator = TrackingScrobbleCoordinator(TrackingProviderRegistry(listOf(provider)), outbox)

        coordinator.scrobble(TrackingScrobbleAction.STOP, watched.copy(progressPercent = 40.0))
        coordinator.scrobble(TrackingScrobbleAction.PAUSE, watched.copy(progressPercent = 85.0))
        assertTrue(outbox.entries().isEmpty())

        coordinator.scrobble(TrackingScrobbleAction.STOP, watched)
        assertEquals(listOf(TrackingProviderId.TRAKT), outbox.entries().map { it.provider })
    }

    // ─── Marks and unmarks made by hand (#1523) ───

    @Test
    fun `a failed unmark is kept and replayed as a removal`() = runBlocking {
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.FETCH_WEBSITE, watched, removal = true)

        outbox.drain()
        assertEquals(1, outbox.entries().size)

        websiteWriter.fail = false
        outbox.drain()

        assertTrue(outbox.entries().isEmpty())
        assertEquals(listOf(2 to episode), websiteWriter.removed)
        assertTrue(websiteWriter.added.isEmpty())
    }

    @Test
    fun `the last of a mark and an unmark of a title is what waits`() = runBlocking {
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.FETCH_WEBSITE, watched)
        outbox.enqueue(TrackingProviderId.FETCH_WEBSITE, watched, removal = true)
        assertEquals(listOf(true), outbox.entries().map { it.removal })

        outbox.enqueue(TrackingProviderId.FETCH_WEBSITE, watched)
        assertEquals(listOf(false), outbox.entries().map { it.removal })
    }

    @Test
    fun `a mark or unmark that got through directly drops the opposite one still waiting`() = runBlocking {
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.FETCH_WEBSITE, watched)

        // The same kind going through leaves the waiting play alone: it is another play.
        outbox.supersede(TrackingProviderId.FETCH_WEBSITE, profileId = 2, media = episode, removal = false)
        assertEquals(1, outbox.entries().size)
        // Another profile's unmark leaves it alone too.
        outbox.supersede(TrackingProviderId.FETCH_WEBSITE, profileId = 3, media = episode, removal = true)
        assertEquals(1, outbox.entries().size)

        outbox.supersede(TrackingProviderId.FETCH_WEBSITE, profileId = 2, media = episode, removal = true)
        assertTrue(outbox.entries().isEmpty())
    }

    @Test
    fun `a waiting mark is held on screen when kept and again on each retry`() = runBlocking {
        val outbox = outbox()
        val markedAt = now - 5_000
        outbox.enqueue(TrackingProviderId.FETCH_WEBSITE, watched, atMs = markedAt, removal = true)
        assertEquals(listOf(Triple(2, true, markedAt)), websiteWriter.holds)

        outbox.drain()
        assertEquals(2, websiteWriter.holds.size)

        websiteWriter.fail = false
        outbox.drain()
        // Sent: not held again.
        assertEquals(2, websiteWriter.holds.size)
    }

    @Test
    fun `a mark dated long ago is kept for as long as any other`() = runBlocking {
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.TRAKT, watched, atMs = now - 2 * ScrobbleOutbox.MAX_AGE_MS)

        outbox().drain()
        assertEquals(1, outbox.entries().size)

        now += ScrobbleOutbox.MAX_AGE_MS + 1
        outbox().drain()
        assertTrue(outbox.entries().isEmpty())
    }

    @Test
    fun `a mark with no known date keeps its time and says so on the replay`() = runBlocking {
        traktWriter.fail = false
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.TRAKT, watched, atMs = 1_600_000_000_000L, dateUnknown = true)

        outbox().drain()

        val item = traktWriter.added.single().second
        assertEquals(1_600_000_000_000L, item.watchedAtEpochMs)
        assertTrue(item.dateUnknown)
    }

    @Test
    fun `a manual mark kept for a retry keeps the write's key, through storage too`() = runBlocking {
        traktWriter.fail = false
        val outbox = outbox()
        outbox.enqueue(TrackingProviderId.TRAKT, watched, clientWriteId = "abcdefgh1234")

        // Through storage, as a restart would read it back.
        now += 60_000
        val afterRestart = outbox()
        assertEquals("abcdefgh1234", afterRestart.entries().single().clientWriteId)

        afterRestart.drain()

        val item = traktWriter.added.single().second
        assertEquals("abcdefgh1234", item.clientWriteId)
    }

    @Test
    fun `entries round-trip through storage`() {
        val entry = ScrobbleOutbox.Entry(TrackingProviderId.ANILIST, watched, watchedAtMs = 123L, attempts = 4, lastAttemptAtMs = 456L)
        val decoded = ScrobbleOutbox.decodeEntry(ScrobbleOutbox.encode(listOf(entry)).single() as kotlinx.serialization.json.JsonObject)
        assertEquals(entry, decoded)

        // An entry kept before #1532 stored no key, and reads back without one.
        val keyed = ScrobbleOutbox.Entry(TrackingProviderId.ANILIST, watched, watchedAtMs = 123L, attempts = 4, lastAttemptAtMs = 456L, clientWriteId = "abcdefgh1234")
        assertEquals(keyed, ScrobbleOutbox.decodeEntry(ScrobbleOutbox.encode(listOf(keyed)).single() as kotlinx.serialization.json.JsonObject))
    }
}
