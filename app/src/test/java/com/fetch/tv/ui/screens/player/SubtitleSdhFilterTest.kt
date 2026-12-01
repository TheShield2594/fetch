package com.fetch.tv.ui.screens.player

import android.graphics.Bitmap
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.text.TextOutput
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SubtitleSdhFilterTest {

    private fun filter(text: String) = SubtitleSdhFilter.filterPlainText(text)

    @Test
    fun `a cue that is only a sound description is dropped`() {
        assertNull(filter("[MUSIC PLAYING]"))
        assertNull(filter("(sighs)"))
        assertNull(filter("[door slams]\n(footsteps)"))
    }

    @Test
    fun `sound descriptions are removed from spoken lines`() {
        assertEquals("Get out!", filter("[door slams] Get out!"))
        assertEquals("That's funny", filter("(laughs) That's funny"))
        assertEquals("Wait for me", filter("Wait (panting) for me"))
    }

    @Test
    fun `speaker labels are removed`() {
        assertEquals("Hello", filter("JOHN: Hello"))
        assertEquals("Hi", filter("[Bob]: Hi"))
        assertEquals("Fine", filter("DR. SMITH (V.O.): Fine"))
    }

    @Test
    fun `dialogue dashes survive speaker label removal`() {
        assertEquals("- Hi\n- Hey", filter("- JOHN: Hi\n- MARY: Hey"))
    }

    @Test
    fun `lines left holding only a dash are dropped`() {
        assertEquals("- Fine.", filter("- [sighs]\n- Fine."))
    }

    @Test
    fun `caption chevrons are removed before the speaker label`() {
        assertEquals("Hello there", filter(">> Hello there"))
        assertEquals("Once upon a time", filter(">> NARRATOR: Once upon a time"))
        assertEquals("New topic", filter(">>> New topic"))
    }

    @Test
    fun `numbers in parentheses are kept`() {
        assertEquals("Chapter (2)", filter("Chapter (2)"))
    }

    @Test
    fun `parentheses holding non-latin text are kept`() {
        assertEquals("你好 (笑)", filter("你好 (笑)"))
    }

    @Test
    fun `full-width parentheses are removed like ascii ones`() {
        assertEquals("ok", filter("（laughs） ok"))
    }

    @Test
    fun `plain dialogue is returned unchanged`() {
        val text = "I'll be there\nat noon."
        assertEquals(text, filter(text))
    }

    @Test
    fun `a colon that is not followed by a space is not a speaker label`() {
        assertEquals("Meet at 10:30", filter("Meet at 10:30"))
    }

    @Test
    fun `filterCues drops description-only cues and rewrites the rest`() {
        val description = Cue.Builder().setText("[MUSIC]").build()
        val spoken = Cue.Builder().setText("JOHN: Hi").setLine(0.1f, Cue.LINE_TYPE_FRACTION).build()
        val untouched = Cue.Builder().setText("Plain").build()

        val filtered = SubtitleSdhFilter.filterCues(listOf(description, spoken, untouched))

        assertEquals(2, filtered.size)
        assertEquals("Hi", filtered[0].text.toString())
        assertEquals("rewritten cue keeps its layout", 0.1f, filtered[0].line, 0f)
        assertSame("an unchanged cue is passed through as is", untouched, filtered[1])
    }

    @Test
    fun `filterCues keeps bitmap cues untouched`() {
        val noText = Cue.Builder().setBitmap(mockk<Bitmap>(relaxed = true)).build()
        assertSame(noText, SubtitleSdhFilter.filterCues(listOf(noText)).single())
    }

    @Test
    fun `the text output filters only while enabled`() {
        var enabled = false
        val received = mutableListOf<List<Cue>>()
        val output = SdhFilteringTextOutput(
            delegate = object : TextOutput {
                override fun onCues(cueGroup: CueGroup) {
                    received += cueGroup.cues
                }
            },
            enabled = { enabled }
        )
        val cues = listOf(Cue.Builder().setText("[MUSIC]").build(), Cue.Builder().setText("Hi").build())

        output.onCues(CueGroup(cues, 0L))
        enabled = true
        output.onCues(CueGroup(cues, 0L))

        assertEquals(listOf("[MUSIC]", "Hi"), received[0].map { it.text.toString() })
        assertEquals(listOf("Hi"), received[1].map { it.text.toString() })
    }
}
