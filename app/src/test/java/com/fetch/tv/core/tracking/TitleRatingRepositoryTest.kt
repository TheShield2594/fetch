package com.fetch.tv.core.tracking

import android.content.SharedPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ratings go to every connected tracker and wait on disk when one can't be reached (#652). */
class TitleRatingRepositoryTest {
    // Shared by every repository a test makes, like the app's preferences file across restarts.
    private val prefs = InMemoryPreferences()

    private val movie = TrackingMediaReference(
        kind = TrackingMediaKind.MOVIE,
        title = "The Matrix",
        year = 1999,
        ids = TrackingExternalIds(imdb = "tt0133093", tmdb = 603)
    )

    private var now = 1_700_000_000_000L
    private var activeProfile = 2
    private var blocked = false

    private class Provider(id: TrackingProviderId, signedIn: Boolean) : TrackingProvider {
        override val descriptor = TrackingProviderDescriptor(id, id.name, emptySet())
        val auth = MutableStateFlow(signedIn)
        override val isAuthenticated: StateFlow<Boolean> = auth
    }

    private class Writer(override val providerId: TrackingProviderId) : TrackingRatingWriter {
        var outcome = TrackingRatingWriteOutcome.SAVED
        var stored: Int? = null
        val sent = mutableListOf<Triple<Int, TrackingMediaReference, Int?>>()
        /** When set, a send of this rating says it has started, then waits for [release]. */
        var holdRating: Int? = null
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        override suspend fun setRating(profileId: Int, media: TrackingMediaReference, rating: Int?): TrackingRatingWriteOutcome {
            if (rating != null && rating == holdRating) {
                holding.complete(Unit)
                release.await()
            }
            sent += Triple(profileId, media, rating)
            if (outcome == TrackingRatingWriteOutcome.SAVED) stored = rating
            return outcome
        }

        override suspend fun currentRating(profileId: Int, media: TrackingMediaReference): Int? = stored
    }

    private val trakt = Provider(TrackingProviderId.TRAKT, signedIn = true)
    private val simkl = Provider(TrackingProviderId.SIMKL, signedIn = true)
    private val traktWriter = Writer(TrackingProviderId.TRAKT)
    private val simklWriter = Writer(TrackingProviderId.SIMKL)

    private fun repository() = TitleRatingRepository(
        prefsProvider = { prefs },
        providers = TrackingProviderRegistry(listOf(trakt, simkl)),
        writers = TrackingRatingWriterRegistry(setOf(traktWriter, simklWriter)),
        activeProfileId = { activeProfile },
        ratingBlocked = { blocked },
        clock = { now },
        // No background drains: each test sends what waits by calling drain() itself.
        scope = CoroutineScope(Job().apply { cancel() })
    )

    @Test
    fun ratesOnEveryConnectedTrackerWithoutTheEpisode() = runBlocking {
        val result = repository().rate(movie.copy(episode = TrackingEpisode(season = 1, number = 2)), 8)

        assertEquals(TitleRatingResult.SAVED, result)
        assertEquals(listOf(Triple(2, movie, 8)), traktWriter.sent)
        assertEquals(listOf(Triple(2, movie, 8)), simklWriter.sent)
    }

    @Test
    fun onlyConnectedTrackersAreAskedAndNoneConnectedSaysSo() = runBlocking {
        simkl.auth.value = false
        assertEquals(TitleRatingResult.SAVED, repository().rate(movie, 7))
        assertTrue(simklWriter.sent.isEmpty())

        trakt.auth.value = false
        assertEquals(TitleRatingResult.NOT_CONNECTED, repository().rate(movie, 7))
        assertEquals(1, traktWriter.sent.size)
    }

    @Test
    fun aLockedRestrictedProfileCannotRate() = runBlocking {
        blocked = true
        assertEquals(TitleRatingResult.BLOCKED, repository().rate(movie, 7))
        assertTrue(traktWriter.sent.isEmpty() && simklWriter.sent.isEmpty())
    }

    @Test
    fun aTitleWithNoIdCannotBeRated() = runBlocking {
        assertEquals(TitleRatingResult.NOT_RATABLE, repository().rate(movie.copy(ids = TrackingExternalIds()), 7))
    }

    @Test
    fun anUnreachableTrackerKeepsTheRatingAndItIsSentLater() = runBlocking {
        simklWriter.outcome = TrackingRatingWriteOutcome.RETRY_LATER
        val repository = repository()

        assertEquals(TitleRatingResult.QUEUED, repository.rate(movie, 9))
        val waiting = repository.pending().single()
        assertEquals(TrackingProviderId.SIMKL, waiting.provider)
        assertEquals(9, waiting.rating)
        // The waiting rating is the one shown, before Simkl has it.
        assertEquals(9, repository.currentRating(movie))

        // Survives a restart: a new repository reads it from disk and sends it.
        simklWriter.outcome = TrackingRatingWriteOutcome.SAVED
        val restarted = repository()
        restarted.drain()
        assertTrue(restarted.pending().isEmpty())
        assertEquals(Triple(2, movie, 9), simklWriter.sent.last())
    }

    @Test
    fun anotherProfilesWaitingRatingIsKeptUntilThatProfileIsBack() = runBlocking {
        simklWriter.outcome = TrackingRatingWriteOutcome.RETRY_LATER
        val repository = repository()
        assertEquals(TitleRatingResult.QUEUED, repository.rate(movie, 6))

        // Profile 3 has no Simkl; sign-in state only ever speaks for the active profile, so it
        // must not read as "profile 2 signed out", and profile 2's attempts must not be used up.
        activeProfile = 3
        simkl.auth.value = false
        simklWriter.outcome = TrackingRatingWriteOutcome.SAVED
        repository.drain()
        val waiting = repository.pending().single()
        assertEquals(2, waiting.profileId)
        assertEquals(0, waiting.attempts)
        // Sent once, when it was rated; not again while profile 3 was active.
        assertEquals(1, simklWriter.sent.count { it.third == 6 })

        activeProfile = 2
        simkl.auth.value = true
        repository.drain()
        assertTrue(repository.pending().isEmpty())
        assertEquals(Triple(2, movie, 6), simklWriter.sent.last())
    }

    @Test
    fun anotherProfilesRatingIsStillDroppedOnceTooOld() = runBlocking {
        simklWriter.outcome = TrackingRatingWriteOutcome.RETRY_LATER
        val repository = repository()
        repository.rate(movie, 6)

        activeProfile = 3
        now += TitleRatingRepository.MAX_AGE_MS + 1
        repository.drain()
        assertTrue(repository.pending().isEmpty())
    }

    @Test
    fun aNewRatingWaitsForADrainUnderWaySoTheOlderOneCannotLandLast() = runBlocking {
        simklWriter.outcome = TrackingRatingWriteOutcome.RETRY_LATER
        val repository = repository()
        repository.rate(movie, 4)
        simklWriter.outcome = TrackingRatingWriteOutcome.SAVED
        simklWriter.holdRating = 4

        // The drain is part-way through re-sending the old 4 when the user rates 9.
        val draining = async(Dispatchers.Default) { repository.drain() }
        simklWriter.holding.await()
        val rating = async(Dispatchers.Default) { repository.rate(movie, 9) }
        Thread.sleep(200)
        assertFalse("rate() must wait for the drain under way", rating.isCompleted)

        simklWriter.release.complete(Unit)
        draining.await()
        assertEquals(TitleRatingResult.SAVED, rating.await())
        // The first try that was put in the outbox, its re-send by the drain, then the new rating last.
        assertEquals(listOf(4, 4, 9), simklWriter.sent.map { it.third })
        assertEquals(9, simklWriter.stored)
    }

    @Test
    fun aNewerRatingReplacesTheOneWaitingAndAClearIsKeptToo() = runBlocking {
        simklWriter.outcome = TrackingRatingWriteOutcome.RETRY_LATER
        val repository = repository()
        repository.rate(movie, 9)
        now += 1_000
        repository.rate(movie, null)

        val waiting = repository.pending().single()
        assertNull(waiting.rating)
        assertNull(repository.currentRating(movie))
    }

    @Test
    fun aRatingThatGetsThroughDropsAnOlderOneWaiting() = runBlocking {
        simklWriter.outcome = TrackingRatingWriteOutcome.RETRY_LATER
        val repository = repository()
        repository.rate(movie, 4)
        simklWriter.outcome = TrackingRatingWriteOutcome.SAVED
        repository.rate(movie, 6)

        assertTrue(repository.pending().isEmpty())
        assertEquals(6, repository.currentRating(movie))
    }

    @Test
    fun rejectedEverywhereIsReportedAndNotKept() = runBlocking {
        traktWriter.outcome = TrackingRatingWriteOutcome.REJECTED
        simklWriter.outcome = TrackingRatingWriteOutcome.REJECTED
        val repository = repository()

        assertEquals(TitleRatingResult.REJECTED, repository.rate(movie, 5))
        assertTrue(repository.pending().isEmpty())
    }

    @Test
    fun aRatingWaitingForASignedOutTrackerIsDropped() = runBlocking {
        simklWriter.outcome = TrackingRatingWriteOutcome.RETRY_LATER
        val repository = repository()
        repository.rate(movie, 5)
        simkl.auth.value = false

        repository.drain()

        assertTrue(repository.pending().isEmpty())
        assertEquals(1, simklWriter.sent.size)
    }

    @Test
    fun giveUpAfterTheAttemptLimit() = runBlocking {
        simklWriter.outcome = TrackingRatingWriteOutcome.RETRY_LATER
        val repository = repository()
        repository.rate(movie, 5)
        repeat(TitleRatingRepository.MAX_ATTEMPTS) { repository.drain() }
        assertEquals(TitleRatingRepository.MAX_ATTEMPTS, repository.pending().single().attempts)

        repository.drain()

        assertTrue(repository.pending().isEmpty())
    }

    @Test
    fun theCurrentRatingComesFromTheFirstTrackerThatHasOne() = runBlocking {
        traktWriter.stored = null
        simklWriter.stored = 7
        assertEquals(7, repository().currentRating(movie))
        traktWriter.stored = 9
        assertEquals(9, repository().currentRating(movie))
    }

    @Test
    fun outOfRangeRatingsAreRefused() {
        val error = runCatching { runBlocking { repository().rate(movie, 11) } }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun ratingMediaReferenceUsesCatalogImdbAndServerIds() {
        val fromTmdb = ratingMediaReference("movie", "tmdb:603", "The Matrix", "1999", imdbId = "tt0133093")
        assertEquals(TrackingExternalIds(imdb = "tt0133093", tmdb = 603), fromTmdb.ids)
        assertEquals(TrackingMediaKind.MOVIE, fromTmdb.kind)
        assertEquals(1999, fromTmdb.year)

        val fromServer = ratingMediaReference(
            "series",
            "srv1:c1:42",
            "Breaking Bad",
            "2008",
            extraIds = TrackingExternalIds(tvdb = "81189")
        )
        assertEquals(TrackingExternalIds(tvdb = "81189"), fromServer.ids)
        assertNull(fromServer.episode)

        assertTrue(!ratingMediaReference("movie", "srv1:c1:7", "Home video", null).isRatable)
    }

    /** Just enough of SharedPreferences for the outbox, so the test needs no Android runtime. */
    private class InMemoryPreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any?>()

        override fun getAll(): Map<String, *> = values.toMap()
        override fun getString(key: String, defValue: String?): String? = values[key] as String? ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
            values[key] as Set<String>? ?: defValues
        override fun getInt(key: String, defValue: Int): Int = values[key] as Int? ?: defValue
        override fun getLong(key: String, defValue: Long): Long = values[key] as Long? ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = values[key] as Float? ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as Boolean? ?: defValue
        override fun contains(key: String): Boolean = key in values
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener
        ) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val changes = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String, value: String?) = apply { changes[key] = value }
            override fun putStringSet(key: String, values: Set<String>?) = apply { changes[key] = values }
            override fun putInt(key: String, value: Int) = apply { changes[key] = value }
            override fun putLong(key: String, value: Long) = apply { changes[key] = value }
            override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
            override fun remove(key: String) = apply { removed += key }
            override fun clear() = apply { clearAll = true }
            override fun apply() {
                commit()
            }
            override fun commit(): Boolean {
                if (clearAll) values.clear()
                removed.forEach { values.remove(it) }
                changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
                return true
            }
        }
    }
}
