package com.fetch.tv.domain.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProfileBackgroundTest {
    @Test
    fun profilesWithoutASelectionUseTheLegacyBackground() {
        assertNull(resolveProfileBackgroundSelection(profile(id = 1)))
        assertNull(resolveProfileBackgroundSelection(profile(id = 2)))
    }

    @Test
    fun savedSelectionIsRendered() {
        val profile = profile(id = 1, backgroundId = "graphite")

        assertEquals(
            ProfileBackgroundSelection.Catalog("graphite"),
            resolveProfileBackgroundSelection(profile)
        )
    }

    @Test
    fun customBackgroundIsRendered() {
        val profile = profile(id = 1, backgroundUrl = "https://example.com/background.jpg")

        assertEquals(
            ProfileBackgroundSelection.Custom("https://example.com/background.jpg"),
            resolveProfileBackgroundSelection(profile)
        )
    }

    @Test
    fun customBackgroundWinsOverCatalogSelection() {
        val profile = profile(
            id = 1,
            backgroundId = "jade",
            backgroundUrl = "https://example.com/background.jpg"
        )

        assertEquals(
            ProfileBackgroundSelection.Custom("https://example.com/background.jpg"),
            resolveProfileBackgroundSelection(profile)
        )
    }

    @Test
    fun missingProfileHasNoBackground() {
        assertNull(resolveProfileBackgroundSelection(null))
    }

    private fun profile(
        id: Int,
        backgroundId: String? = null,
        backgroundUrl: String? = null
    ) = UserProfile(
        id = id,
        name = "Profile $id",
        avatarColorHex = "#1E88E5",
        profileBackgroundId = backgroundId,
        profileBackgroundUrl = backgroundUrl
    )
}
