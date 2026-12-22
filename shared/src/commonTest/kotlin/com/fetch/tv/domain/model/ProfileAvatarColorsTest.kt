package com.fetch.tv.domain.model

import kotlin.test.Test
import kotlin.test.assertEquals

class ProfileAvatarColorsTest {
    @Test
    fun `an old bright colour is drawn in its muted shade`() {
        assertEquals("#9A3F36", profileAvatarColor("#E53935"))
        assertEquals("#35577F", profileAvatarColor("#1e88e5"))
    }

    @Test
    fun `a background too light for a white picture is drawn darker`() {
        assertEquals("#C25E00", profileAvatarColor("#F9A825"))
        assertEquals("#558B2F", profileAvatarColor("#7cb342"))
    }

    @Test
    fun `a current or unknown colour is kept as stored`() {
        assertEquals("#2F6B4A", profileAvatarColor("#2F6B4A"))
        assertEquals("#123456", profileAvatarColor("#123456"))
    }

    @Test
    fun `the old and new palettes line up name for name`() {
        assertEquals(PROFILE_AVATAR_COLORS.size, LEGACY_PROFILE_AVATAR_COLORS.size)
    }
}
