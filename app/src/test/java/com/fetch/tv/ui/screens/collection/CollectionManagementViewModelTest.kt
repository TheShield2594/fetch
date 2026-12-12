package com.fetch.tv.ui.screens.collection

import android.content.Context
import com.fetch.tv.core.sync.CollectionSyncService
import com.fetch.tv.data.local.CollectionsDataStore
import com.fetch.tv.domain.model.Collection
import com.fetch.tv.ui.screens.ScreenMessage
import com.fetch.tv.ui.screens.ScreenState
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CollectionManagementViewModelTest {

    private val first = Collection(id = "a", title = "A")
    private val second = Collection(id = "b", title = "B")

    private val stored = MutableSharedFlow<List<Collection>>(replay = 1)
    private var source: Flow<List<Collection>> = stored
    private val written = slot<List<Collection>>()

    private val dataStore = mockk<CollectionsDataStore>(relaxed = true) {
        every { collections } answers { source }
    }
    private val syncService = mockk<CollectionSyncService>(relaxed = true)
    private val context = mockk<Context> {
        every { getString(any()) } returns "Unknown error"
    }

    private fun TestScope.viewModel(): CollectionManagementViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return CollectionManagementViewModel(dataStore, syncService, mockk(relaxed = true), context)
            .also { runCurrent() }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `loads, then shows the stored collections`() = runTest {
        val model = viewModel()
        assertEquals(ScreenState.Loading, model.uiState.value.collections)

        stored.emit(listOf(first, second))
        runCurrent()

        assertEquals(ScreenState.Content(listOf(first, second)), model.uiState.value.collections)
    }

    @Test
    fun `a store that can't be read is an error, and retry reads it again`() = runTest {
        source = flow { throw IOException("disk unreadable") }
        val model = viewModel()
        assertEquals(ScreenState.Error(ScreenMessage.Text("disk unreadable")), model.uiState.value.collections)

        source = stored
        stored.emit(listOf(first))
        model.retry()
        runCurrent()

        assertEquals(ScreenState.Content(listOf(first)), model.uiState.value.collections)
    }

    @Test
    fun `reordering before the first read writes nothing`() = runTest {
        val model = viewModel()

        model.moveDown(0)
        model.moveUp(1)
        runCurrent()

        coVerify(exactly = 0) { dataStore.setCollections(any()) }
    }

    @Test
    fun `nothing is exported when the store couldn't be read`() = runTest {
        source = flow { throw IOException("disk unreadable") }
        val model = viewModel()

        assertNull(model.getExportJson())
        assertFalse(model.exportToDownloads(mockk()))
    }

    @Test
    fun `reordering a loaded list writes the new order`() = runTest {
        val model = viewModel()
        stored.emit(listOf(first, second))
        runCurrent()

        model.moveDown(0)
        runCurrent()

        coVerify { dataStore.setCollections(capture(written)) }
        assertEquals(listOf(second, first), written.captured)
    }
}
