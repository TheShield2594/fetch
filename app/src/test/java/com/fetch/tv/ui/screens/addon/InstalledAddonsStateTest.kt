package com.fetch.tv.ui.screens.addon

import com.fetch.tv.R
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.ui.screens.ScreenMessage
import com.fetch.tv.ui.screens.ScreenState
import org.junit.Assert.assertEquals
import org.junit.Test

class InstalledAddonsStateTest {

    private val cinemeta = Addon(
        id = "cinemeta",
        name = "Cinemeta",
        version = "1.0.0",
        description = null,
        logo = null,
        baseUrl = "https://cinemeta.example",
        catalogs = emptyList(),
        types = emptyList(),
        resources = emptyList()
    )
    private val failed = ScreenState.Error(ScreenMessage.Resource(R.string.addon_list_load_failed))

    @Test
    fun `a list on screen stays while it is read again, and through a failed read`() {
        val shown = ScreenState.Content(listOf(cinemeta))
        assertEquals(ScreenState.Content(listOf(cinemeta), refreshing = true), shown.reloading())
        assertEquals(shown, shown.reloading().failed())
    }

    @Test
    fun `with nothing to show, a reload is loading and a failure offers a retry`() {
        assertEquals(ScreenState.Loading, ScreenState.Content(emptyList<Addon>()).reloading())
        assertEquals(ScreenState.Loading, failed.reloading())
        assertEquals(failed, ScreenState.Loading.failed())
        assertEquals(failed, ScreenState.Content(emptyList<Addon>()).failed())
    }

    @Test
    fun `the readers' list is empty until the addons arrive`() {
        assertEquals(emptyList<Addon>(), AddonManagerUiState().installedAddons)
        assertEquals(listOf(cinemeta), AddonManagerUiState(installed = ScreenState.Content(listOf(cinemeta))).installedAddons)
    }
}
