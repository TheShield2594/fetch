package com.fetch.tv.core.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

class JsonThreeWayMergeTest {

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private fun merge(base: String?, local: String, remote: String): JsonElement? =
        JsonThreeWayMerge.merge(base?.let(::json), json(local), json(remote))

    @Test
    fun `fields changed on different sides both survive`() {
        val merged = merge(
            base = """{"preferHdr":true,"maxResults":0}""",
            local = """{"preferHdr":false,"maxResults":0}""",
            remote = """{"preferHdr":true,"maxResults":5}"""
        )
        assertEquals(json("""{"preferHdr":false,"maxResults":5}"""), merged)
    }

    @Test
    fun `a field both sides changed differently goes to local`() {
        val merged = merge(
            base = """{"maxResults":0}""",
            local = """{"maxResults":3}""",
            remote = """{"maxResults":5}"""
        )
        assertEquals(json("""{"maxResults":3}"""), merged)
    }

    @Test
    fun `a field left out - a default - on one side is a change like any other`() {
        val merged = merge(
            base = """{"preferHdr":false,"exclude3d":false}""",
            local = """{"exclude3d":false}""",
            remote = """{"preferHdr":false,"exclude3d":true}"""
        )
        assertEquals(json("""{"exclude3d":true}"""), merged)
    }

    @Test
    fun `string lists merge as sets - keeping additions and removals from both sides`() {
        val merged = merge(
            base = """{"preferredReleaseGroups":["A","B"]}""",
            local = """{"preferredReleaseGroups":["A","B","C"]}""",
            remote = """{"preferredReleaseGroups":["B","D"]}"""
        )
        assertEquals(json("""{"preferredReleaseGroups":["B","C","D"]}"""), merged)
    }

    @Test
    fun `a list left out because it is empty reads as an empty list`() {
        val merged = merge(
            base = """{}""",
            local = """{"preferredReleaseGroups":["Local"]}""",
            remote = """{"excludedKeywords":["CAM"],"preferredReleaseGroups":["Web"]}"""
        )
        assertEquals(json("""{"excludedKeywords":["CAM"],"preferredReleaseGroups":["Local","Web"]}"""), merged)

        val emptied = merge(
            base = """{"preferredReleaseGroups":["A"]}""",
            local = """{}""",
            remote = """{"preferredReleaseGroups":["A","B"]}"""
        )
        assertEquals(json("""{"preferredReleaseGroups":["B"]}"""), emptied)
    }

    @Test
    fun `a reorder made only locally is kept`() {
        val merged = merge(
            base = """{"preferredCodecs":["AVC","HEVC"]}""",
            local = """{"preferredCodecs":["HEVC","AVC"]}""",
            remote = """{"preferredCodecs":["AVC","HEVC","AV1"]}"""
        )
        // AV1 goes after HEVC, the codec it followed on the website.
        assertEquals(json("""{"preferredCodecs":["HEVC","AV1","AVC"]}"""), merged)
    }

    @Test
    fun `objects with ids merge by id - field by field`() {
        val merged = merge(
            base = """{"filters":[{"id":"1","name":"HDR","isEnabled":true},{"id":"2","name":"DV","isEnabled":true}]}""",
            local = """{"filters":[{"id":"1","name":"HDR","isEnabled":false},{"id":"2","name":"DV","isEnabled":true}]}""",
            remote = """{"filters":[{"id":"1","name":"HDR10","isEnabled":true},{"id":"3","name":"Atmos","isEnabled":true}]}"""
        )
        // Remote dropped filter 2, which the TV left alone; filter 1 keeps both sides' edits.
        assertEquals(
            json("""{"filters":[{"id":"1","name":"HDR10","isEnabled":false},{"id":"3","name":"Atmos","isEnabled":true}]}"""),
            merged
        )
    }

    @Test
    fun `an element removed on one side and changed on the other follows local`() {
        val removedRemotely = merge(
            base = """{"filters":[{"id":"1","isEnabled":true}]}""",
            local = """{"filters":[{"id":"1","isEnabled":false}]}""",
            remote = """{"filters":[]}"""
        )
        assertEquals(json("""{"filters":[{"id":"1","isEnabled":false}]}"""), removedRemotely)

        val removedLocally = merge(
            base = """{"filters":[{"id":"1","isEnabled":true}]}""",
            local = """{"filters":[]}""",
            remote = """{"filters":[{"id":"1","isEnabled":false}]}"""
        )
        assertEquals(json("""{"filters":[]}"""), removedLocally)
    }

    @Test
    fun `badge imports match by source address - ignoring case`() {
        val merged = merge(
            base = """{"imports":[{"sourceUrl":"https://a.example/b.json","isActive":true,"groups":[]}]}""",
            local = """{"imports":[{"sourceUrl":"https://A.example/b.json","isActive":true,"groups":[{"id":"g","name":"Local"}]}]}""",
            remote = """{"imports":[{"sourceUrl":"https://a.example/b.json","isActive":true,"groups":[]},{"sourceUrl":"https://c.example","isActive":false,"groups":[]}]}"""
        )
        assertEquals(
            json(
                """{"imports":[{"sourceUrl":"https://A.example/b.json","isActive":true,"groups":[{"id":"g","name":"Local"}]},""" +
                    """{"sourceUrl":"https://c.example","isActive":false,"groups":[]}]}"""
            ),
            merged
        )
    }

    @Test
    fun `objects without ids are taken from local whole`() {
        val merged = merge(
            base = """{"rows":[{"a":1}]}""",
            local = """{"rows":[{"a":2}]}""",
            remote = """{"rows":[{"a":1},{"a":3}]}"""
        )
        assertEquals(json("""{"rows":[{"a":2}]}"""), merged)
    }

    @Test
    fun `with no base - local wins wherever the sides differ and remote-only fields stay`() {
        val merged = merge(
            base = null,
            local = """{"maxResults":3,"preferredReleaseGroups":["A"]}""",
            remote = """{"maxResults":5,"preferredReleaseGroups":["B"],"exclude3d":false}"""
        )
        assertEquals(json("""{"maxResults":3,"preferredReleaseGroups":["A","B"],"exclude3d":false}"""), merged)
    }
}
