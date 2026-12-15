package com.fetch.tv.data.mdblist

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MdbListValuesTest {
    private fun json(value: String): JsonObject = Json.parseToJsonElement(value).jsonObject

    @Test
    fun `text is the first non-blank value, trimmed`() {
        val o = json("""{"a":"  ","b":null,"c":" x ","d":5}""")
        assertEquals("x", o.text("a", "b", "c"))
        assertEquals("5", o.text("d"))
        assertNull(o.text("a", "missing"))
    }

    @Test
    fun `numbers come as numbers, strings or whole decimals`() {
        val o = json("""{"a":12,"b":"13","c":14.0,"d":14.5,"e":"x","big":4294967296}""")
        assertEquals(12L, o.number("a"))
        assertEquals(13L, o.number("b"))
        assertEquals(14L, o.number("c"))
        assertNull(o.number("d"))
        assertEquals(12L, o.number("e", "a"))
        assertEquals(4_294_967_296L, o.number("big"))
        assertNull(o.integer("big"))
        assertEquals(12, o.integer("a"))
    }

    @Test
    fun `flags are booleans only`() {
        val o = json("""{"a":true,"b":"false","c":1}""")
        assertEquals(true, o.flag("a"))
        assertEquals(false, o.flag("b"))
        assertNull(o.flag("c"))
    }

    @Test
    fun `timestamps in each of MDBList's forms`() {
        assertEquals(1_738_517_302_000L, mdbListTimestampMillis("2025-02-02T17:28:22Z"))
        assertEquals(1_738_517_302_000L, mdbListTimestampMillis("2025-02-02T18:28:22+01:00"))
        assertEquals(1_738_517_302_000L, mdbListTimestampMillis("2025-02-02 17:28:22"))
        assertEquals(1_738_517_302_500L, mdbListTimestampMillis("2025-02-02 17:28:22.500000"))
        assertNull(mdbListTimestampMillis("2025-02-02"))
        assertNull(mdbListTimestampMillis("soon"))
    }

    @Test
    fun `dates fall back to the day`() {
        assertEquals(1_738_517_302_000L, mdbListDateMillis("2025-02-02T17:28:22Z"))
        assertEquals(1_738_454_400_000L, mdbListDateMillis("2025-02-02"))
        assertEquals(1_738_454_400_000L, mdbListDateMillis("2025-02-02T17:28"))
        assertNull(mdbListDateMillis("soon"))
    }

    @Test
    fun `images keep full URLs and resolve TMDB paths`() {
        assertEquals("https://x/p.jpg", mdbListImageUrl("https://x/p.jpg", "w500"))
        assertEquals("https://image.tmdb.org/t/p/w500/p.jpg", mdbListImageUrl("/p.jpg", "w500"))
        assertNull(mdbListImageUrl("//x/p.jpg", "w500"))
        assertNull(mdbListImageUrl("p.jpg", "w500"))
        assertNull(mdbListImageUrl(null, "w500"))
    }

    @Test
    fun `pagination by cursor, by offset, and when it says nothing`() {
        val cursor = MdbListPagination.of(json("""{"pagination":{"next_cursor":"abc","has_more":true}}"""))
        assertEquals("abc", cursor.cursor)
        assertTrue(cursor.hasMore)

        val offset = MdbListPagination.of(json("""{"offset":0,"limit":100,"total":250}"""))
        assertTrue(offset.hasMore)
        assertEquals(100, offset.nextOffset)

        val last = MdbListPagination.of(json("""{"pagination":{"offset":200,"limit":100,"total":250}}"""))
        assertFalse(last.hasMore)
        assertNull(last.nextOffset)

        assertFalse(MdbListPagination.of(json("{}")).hasMore)
        assertNull(MdbListPagination.of(json("""{"has_more":true,"offset":0,"limit":0}""")).nextOffset)
        assertNull(MdbListPagination.of(json("""{"has_more":true,"offset":2147483600,"limit":100}""")).nextOffset)
    }

    @Test
    fun `released order turns round when newest came first`() {
        assertEquals(listOf("1999", "2005", "2020"), listOf("2020", "2005", "1999").mdbListOldestFirst { it })
        assertEquals(listOf("1999", "2020"), listOf("1999", "2020").mdbListOldestFirst { it })
        assertEquals(listOf<String?>(null, null), listOf<String?>(null, null).mdbListOldestFirst { it })
    }
}
