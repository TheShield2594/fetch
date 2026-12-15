package com.fetch.tv.data.repository

import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.tmdb.TmdbService
import com.fetch.tv.core.tracking.ScrobbleOutbox
import com.fetch.tv.core.tracking.TrackingHistoryWriter
import com.fetch.tv.core.tracking.TrackingHistoryWriterRegistry
import com.fetch.tv.core.tracking.TrackingMutationResult
import com.fetch.tv.core.tracking.TrackingProgressProvider
import com.fetch.tv.core.tracking.TrackingProgressProviderRegistry
import com.fetch.tv.core.tracking.TrackingProviderId
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.data.local.TraktSettingsDataStore
import com.fetch.tv.data.local.WatchProgressPreferences
import com.fetch.tv.data.local.WatchProgressSource
import com.fetch.tv.data.local.WatchedItemsPreferences
import com.fetch.tv.data.mediaserver.ServerWatched
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.domain.repository.MetaRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The confirmed writes the calendar uses: they wait for every connected tracker, say whether all
 * of them took the change, and put this TV's own record back when one didn't.
 */
class WatchProgressRepositoryConfirmedWritesTest {
    @Test
    fun `a completion every tracker takes is confirmed and kept`() = runTest {
        val harness = harness(writerFails = false)

        val saved = harness.repository.markAsCompletedConfirmed(episode())

        assertTrue(saved)
        coVerify(exactly = 1) { harness.writer.addToHistory(1, any()) }
        coVerify(exactly = 0) { harness.watchedPreferences.unmarkAsWatched(any(), any(), any(), profileId = any()) }
    }

    @Test
    fun `a completion a tracker rejects is reported and taken back on this TV`() = runTest {
        val harness = harness(writerFails = true)

        val saved = harness.repository.markAsCompletedConfirmed(episode())

        assertFalse(saved)
        coVerify(exactly = 1) { harness.watchedPreferences.unmarkAsWatched("tt1", 2, 5, profileId = 1) }
        coVerify(exactly = 1) { harness.progressPreferences.removeProgress("tt1", 2, 5, 1) }
    }

    @Test
    fun `a removal a tracker rejects is reported and marked watched again on this TV`() = runTest {
        val harness = harness(writerFails = true)

        val removed = harness.repository.removeFromHistoryConfirmed("tt1", "tt1:2:5", 2, 5)

        assertFalse(removed)
        coVerify(exactly = 1) {
            harness.watchedPreferences.markAsWatched(
                match { it.contentId == "tt1" && it.season == 2 && it.episode == 5 },
                profileId = 1
            )
        }
    }

    @Test
    fun `a removal every tracker takes is confirmed`() = runTest {
        val harness = harness(writerFails = false)

        assertTrue(harness.repository.removeFromHistoryConfirmed("tt1", "tt1:2:5", 2, 5))
        coVerify(exactly = 0) { harness.watchedPreferences.markAsWatched(any(), profileId = any()) }
    }

    @Test
    fun `the unconfirmed completion still keeps the mark when a tracker rejects it`() = runTest {
        val harness = harness(writerFails = true)

        harness.repository.markAsCompleted(episode())

        coVerify(exactly = 0) { harness.watchedPreferences.unmarkAsWatched(any(), any(), any(), profileId = any()) }
    }

    @Test
    fun `a completion a tracker answers without finding is reported and taken back`() = runTest {
        val harness = harness(writerFails = false, writerFindsItems = false)

        val saved = harness.repository.markAsCompletedConfirmed(episode())

        assertFalse(saved)
        coVerify(exactly = 1) { harness.watchedPreferences.unmarkAsWatched("tt1", 2, 5, profileId = 1) }
    }

    @Test
    fun `a removal a tracker answers without finding is reported and marked watched again`() = runTest {
        val harness = harness(writerFails = false, writerFindsItems = false)

        val removed = harness.repository.removeFromHistoryConfirmed("tt1", "tt1:2:5", 2, 5)

        assertFalse(removed)
        coVerify(exactly = 1) { harness.watchedPreferences.markAsWatched(any(), profileId = 1) }
    }

    @Test
    fun `a completion a media server mirror fails is reported and taken back`() = runTest {
        val harness = harness(writerFails = false, mirrorFails = true)

        val saved = harness.repository.markAsCompletedConfirmed(episode())

        assertFalse(saved)
        coVerify(exactly = 1) { harness.watchedPreferences.unmarkAsWatched("tt1", 2, 5, profileId = 1) }
    }

    @Test
    fun `a removal a media server mirror fails is reported and marked watched again`() = runTest {
        val harness = harness(writerFails = false, mirrorFails = true)

        val removed = harness.repository.removeFromHistoryConfirmed("tt1", "tt1:2:5", 2, 5)

        assertFalse(removed)
        coVerify(exactly = 1) { harness.watchedPreferences.markAsWatched(any(), profileId = 1) }
    }

    // ─── Unconfirmed marks and unmarks a tracker fails wait to be sent again (#1523) ───

    @Test
    fun `an unmark a tracker fails is kept to send again`() = runTest {
        val harness = harness(writerFails = true)

        harness.repository.removeFromHistory("tt1", "tt1:2:5", 2, 5)

        coVerify(exactly = 1) {
            harness.outbox.enqueue(
                TrackingProviderId.entries.first(),
                match { it.profileId == 1 && it.media.episode?.season == 2 && it.media.episode?.number == 5 },
                any(),
                removal = true,
                dateUnknown = any()
            )
        }
    }

    @Test
    fun `each episode of a batch unmark a tracker fails is kept`() = runTest {
        val harness = harness(writerFails = true)

        harness.repository.removeFromHistoryBatch("tt1", null, listOf(Triple(1, 1, null), Triple(1, 2, null)))

        coVerify(exactly = 2) { harness.outbox.enqueue(any(), any(), any(), removal = true, dateUnknown = any()) }
    }

    @Test
    fun `a mark a tracker fails is kept with the time it was marked`() = runTest {
        val harness = harness(writerFails = true)

        harness.repository.markAsCompletedAt(listOf(episode()), watchedAt = { 1_600_000_000_000L }, dateUnknown = true)

        coVerify(exactly = 1) {
            harness.outbox.enqueue(
                TrackingProviderId.entries.first(),
                any(),
                1_600_000_000_000L,
                removal = false,
                dateUnknown = true,
                clientWriteId = any()
            )
        }
    }

    @Test
    fun `a confirmed mark or unmark a tracker fails is reported, not kept`() = runTest {
        val harness = harness(writerFails = true)

        harness.repository.markAsCompletedConfirmed(episode())
        harness.repository.removeFromHistoryConfirmed("tt1", "tt1:2:5", 2, 5)

        coVerify(exactly = 0) { harness.outbox.enqueue(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `an unmark that goes through drops a mark still waiting for the title`() = runTest {
        val harness = harness(writerFails = false)

        harness.repository.removeFromHistory("tt1", "tt1:2:5", 2, 5)

        coVerify(exactly = 1) { harness.outbox.supersede(TrackingProviderId.entries.first(), 1, any(), removal = true) }
        coVerify(exactly = 0) { harness.outbox.enqueue(any(), any(), any(), any(), any()) }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun harness(
        writerFails: Boolean,
        writerFindsItems: Boolean = true,
        mirrorFails: Boolean = false
    ): Harness {
        val providerId = TrackingProviderId.entries.first()
        val provider = mockk<TrackingProgressProvider>(relaxed = true)
        every { provider.providerId } returns providerId
        every { provider.isAuthenticated } returns flowOf(true)

        val writer = mockk<TrackingHistoryWriter>()
        every { writer.providerId } returns providerId
        if (writerFails) {
            coEvery { writer.addToHistory(any(), any()) } throws IllegalStateException("rejected")
            coEvery { writer.removeFromHistory(any(), any()) } throws IllegalStateException("rejected")
        } else {
            val result = TrackingMutationResult(1, notFoundCount = if (writerFindsItems) 0 else 1)
            coEvery { writer.addToHistory(any(), any()) } returns result
            coEvery { writer.removeFromHistory(any(), any()) } returns result
        }
        val outbox = mockk<ScrobbleOutbox>(relaxed = true)
        val serverWatched = mockk<ServerWatched>(relaxed = true)
        every { serverWatched.apply(any(), any(), any()) } returns null
        every { serverWatched.mirror(any(), any(), any()) } answers {
            if (mirrorFails) GlobalScope.launch { thirdArg<suspend () -> Unit>().invoke() } else null
        }

        val profileManager = mockk<ProfileManager>()
        every { profileManager.activeProfileId } returns MutableStateFlow(1)
        val progressPreferences = mockk<WatchProgressPreferences>(relaxed = true)
        coEvery { progressPreferences.getAllRawEntries(any()) } returns emptyMap()
        val watchedPreferences = mockk<WatchedItemsPreferences>(relaxed = true)
        val traktSettings = mockk<TraktSettingsDataStore>(relaxed = true)
        every { traktSettings.watchProgressSource } returns MutableStateFlow(WatchProgressSource.FETCH_SYNC)

        val repository = WatchProgressRepositoryImpl(
            watchProgressPreferences = progressPreferences,
            traktSettingsDataStore = traktSettings,
            layoutPreferenceDataStore = mockk<LayoutPreferenceDataStore>(relaxed = true),
            watchedItemsPreferences = watchedPreferences,
            metadataHydrator = ProgressMetadataHydrator(
                mockk<MetaRepository>(relaxed = true),
                mockk<TmdbService>(relaxed = true)
            ),
            profileManager = profileManager,
            trackingProgressProviders = TrackingProgressProviderRegistry(setOf(provider)),
            trackingHistoryWriters = TrackingHistoryWriterRegistry(setOf(writer)),
            serverWatched = serverWatched,
            outbox = outbox
        )
        return Harness(repository, writer, progressPreferences, watchedPreferences, outbox)
    }

    private fun episode() = WatchProgress(
        contentId = "tt1",
        contentType = "series",
        name = "Show",
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "tt1:2:5",
        season = 2,
        episode = 5,
        episodeTitle = null,
        position = 1L,
        duration = 1L,
        lastWatched = 100L
    )

    private data class Harness(
        val repository: WatchProgressRepositoryImpl,
        val writer: TrackingHistoryWriter,
        val progressPreferences: WatchProgressPreferences,
        val watchedPreferences: WatchedItemsPreferences,
        val outbox: ScrobbleOutbox
    )
}
