package com.fetch.tv.data.parental

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ParentalGuideTest {

    @Test
    fun `the guide's address is built for IMDb ids only`() {
        assertEquals("https://api.tiffara.com/titles/tt0133093/parentsGuide", ParentalGuide.url("tt0133093"))
        assertEquals("https://guide.example/titles/tt1/parentsGuide", ParentalGuide.url("tt1", "https://guide.example"))
        assertNull(ParentalGuide.url("tmdb:603"))
        assertNull(ParentalGuide.url("tt1/../x"))
    }

    @Test
    fun `each category takes its most voted severity unless none had as many votes and worst first`() {
        val body = """{"parentsGuide":[
          {"category":"VIOLENCE","severityBreakdowns":[{"severityLevel":"none","voteCount":3},{"severityLevel":"moderate","voteCount":40},{"severityLevel":"severe","voteCount":10}]},
          {"category":"SEXUAL_CONTENT","severityBreakdowns":[{"severityLevel":"severe","voteCount":9}]},
          {"category":"PROFANITY","severityBreakdowns":[{"severityLevel":"none","voteCount":20},{"severityLevel":"mild","voteCount":20}]},
          {"category":"FRIGHTENING_INTENSE_SCENES","severityBreakdowns":[{"severityLevel":"mild","voteCount":2}]},
          {"category":"SOMETHING_NEW","severityBreakdowns":[{"severityLevel":"severe","voteCount":99}]}
        ],"extra":true}"""
        assertEquals(
            listOf(ParentalWarning("Nudity", "Severe"), ParentalWarning("Violence", "Moderate"), ParentalWarning("Frightening", "Mild")),
            ParentalGuide.parse(body),
        )
        assertNull(ParentalGuide.parse("not json"))
        assertEquals(emptyList(), ParentalGuide.parse("""{"parentsGuide":[]}"""))
    }

    @Test
    fun `the rating leads the lines`() {
        assertEquals(
            listOf(ParentalWarning("Rated", "R"), ParentalWarning("Violence", "Mild")),
            ParentalGuide.lines("R", listOf(ParentalWarning("Violence", "Mild"))),
        )
        assertTrue(ParentalGuide.lines(" ", emptyList()).isEmpty())
    }
}
