package com.fetch.tv.core.parental

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.fetch.tv.TestPreferencesStore
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.data.local.KidsRules
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class ScreenTimeManagerTest {

    /** A store whose writes can be held open, or made to fail, from the test. */
    private class HeldStore(val inner: TestPreferencesStore = TestPreferencesStore()) : DataStore<Preferences> {
        var hold: CompletableDeferred<Unit>? = null
        val writing = CompletableDeferred<Unit>()
        var failNext = false
        /** Held after the write commits instead of before: the caller waits on its acknowledgement. */
        var holdAfterCommit = false

        override val data: Flow<Preferences> = inner.data

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            if (!holdAfterCommit) awaitHold()
            if (failNext) {
                failNext = false
                throw java.io.IOException("disk full")
            }
            return inner.updateData(transform).also { if (holdAfterCommit) awaitHold() }
        }

        private suspend fun awaitHold() {
            hold?.let {
                writing.complete(Unit)
                it.await()
            }
        }
    }

    private val profileId = 2
    private val now = LocalDateTime.of(2026, 11, 2, 15, 0)

    private fun manager(store: ScreenTimeStore): ScreenTimeManager {
        val parental = mockk<ParentalControls> {
            every { activeKidsRules } returns MutableStateFlow(KidsRules(dailyMinutes = 1))
        }
        val profiles = mockk<ProfileManager> {
            every { activeProfileId } returns MutableStateFlow(profileId)
        }
        // Wall clock at 0, so recording never starts a save of its own.
        return ScreenTimeManager(parental, profiles, store, { now }, { 0L })
    }

    @Test
    fun `playback being saved still counts while the write is under way, and once only after it`() = runTest {
        val prefs = HeldStore()
        val store = ScreenTimeStore(prefs)
        val screenTime = manager(store)
        screenTime.recordPlayback(50_000L)
        assertEquals(ScreenTimeStatus.Allowed(10_000L), screenTime.status())

        val hold = CompletableDeferred<Unit>()
        prefs.hold = hold
        val saving = launch { screenTime.flush() }
        prefs.writing.await()

        assertEquals(ScreenTimeStatus.Allowed(10_000L), screenTime.status())

        prefs.hold = null
        hold.complete(Unit)
        saving.join()

        assertEquals(ScreenTimeStatus.Allowed(10_000L), screenTime.status())
        assertEquals(50_000L, store.days().getValue(profileId).watchedMs)
    }

    @Test
    fun `a save cancelled after its write committed doesn't save the batch again`() = runTest {
        val prefs = HeldStore()
        val store = ScreenTimeStore(prefs)
        val screenTime = manager(store)
        screenTime.recordPlayback(50_000L)

        val hold = CompletableDeferred<Unit>()
        prefs.hold = hold
        prefs.holdAfterCommit = true
        val saving = launch { screenTime.flush() }
        prefs.writing.await()
        // The caller goes away while the committed write is still being acknowledged.
        saving.cancel()
        prefs.hold = null
        hold.complete(Unit)
        saving.join()

        screenTime.flush()

        assertEquals(50_000L, store.days().getValue(profileId).watchedMs)
        assertEquals(ScreenTimeStatus.Allowed(10_000L), screenTime.status())
    }

    @Test
    fun `a batch that can't be written stays counted and goes with the next save`() = runTest {
        val prefs = HeldStore()
        val store = ScreenTimeStore(prefs)
        val screenTime = manager(store)
        screenTime.recordPlayback(50_000L)

        prefs.failNext = true
        val failed = runCatching { screenTime.flush() }
        assertTrue(failed.isFailure)
        assertEquals(ScreenTimeStatus.Allowed(10_000L), screenTime.status())

        screenTime.flush()

        assertEquals(ScreenTimeStatus.Allowed(10_000L), screenTime.status())
        assertEquals(50_000L, store.days().getValue(profileId).watchedMs)
    }
}
