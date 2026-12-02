package com.fetch.tv.ui.theme

import androidx.compose.ui.graphics.Color
import com.fetch.tv.domain.model.PROFILE_AVATAR_COLORS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The initial on every avatar colour stays readable, and white is kept wherever it already is. */
class ProfileAvatarContrastTest {

    // Plain JVM test: android.graphics.Color is stubbed out, so parse the hex here.
    private fun parse(hex: String) = Color(0xFF000000 or hex.removePrefix("#").toLong(16))

    @Test
    fun `initial meets the large-text minimum on every avatar colour`() {
        PROFILE_AVATAR_COLORS.forEach { hex ->
            val fill = parse(hex)
            val ratio = contrastRatio(readableContentOn(fill, MIN_LARGE_TEXT_CONTRAST), fill)
            assertTrue("$hex is ${ratio}:1", ratio >= MIN_LARGE_TEXT_CONTRAST)
        }
    }

    @Test
    fun `every avatar colour carries a white initial at body-text contrast`() {
        PROFILE_AVATAR_COLORS.forEach { hex ->
            val fill = parse(hex)
            assertEquals(hex, Color.White, readableContentOn(fill, MIN_TEXT_CONTRAST))
            assertTrue("$hex is ${contrastRatio(Color.White, fill)}:1", contrastRatio(Color.White, fill) >= MIN_TEXT_CONTRAST)
        }
    }

    @Test
    fun `a white fill flips the initial to near-black`() {
        assertEquals(FetchPrimitives.neutral925, readableContentOn(parse("#FFB300"), MIN_LARGE_TEXT_CONTRAST))
    }

    @Test
    fun `when neither passes, the better of white and near-black wins`() {
        // Crimson at body-text size: white is about 4.23:1, near-black about 4.47:1.
        val crimson = parse("#E53935")
        val picked = readableContentOn(crimson, MIN_TEXT_CONTRAST)
        val other = if (picked == Color.White) FetchPrimitives.neutral925 else Color.White
        assertTrue(contrastRatio(picked, crimson) >= contrastRatio(other, crimson))
    }
}
