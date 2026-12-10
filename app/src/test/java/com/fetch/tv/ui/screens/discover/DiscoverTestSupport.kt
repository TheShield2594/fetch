package com.fetch.tv.ui.screens.discover

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf

/** Discover's TMDB source while TMDB can't be used: every type browses the addons' catalogs. */
internal fun noTmdb(): DiscoverTmdbSource = mockk { every { language } returns flowOf(null) }
