package com.fetch.tv.core.streams

import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.StreamBehaviorHints
import com.fetch.tv.domain.model.StreamClientResolve
import com.fetch.tv.domain.model.StreamClientResolveParsed
import com.fetch.tv.domain.model.StreamClientResolveRaw
import com.fetch.tv.domain.model.StreamClientResolveStream
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

class StreamBadgeRulesTest {
    @Test
    fun `parses fusion badge json and drops unusable filters`() {
        val import = StreamBadgeRulesParser.parse(
            sourceUrl = " https://example.com/badges.json ",
            payload = fusionPayload()
        )

        assertEquals("https://example.com/badges.json", import.sourceUrl)
        assertEquals(2, import.filters.size)
        assertEquals("Dolby Vision", import.filters[0].name)
        assertEquals("#102030", import.filters[0].tagColor)
        assertEquals("filled", import.filters[0].tagStyle)
        assertEquals(1, import.groups.size)
        assertEquals("Quality", import.groups[0].name)
    }

    @Test
    fun `keeps at most the filters the matcher compiles`() {
        val filters = (1..RegexGuard.MAX_BADGE_FILTERS + 50).joinToString(",") { """{"name":"B$it","pattern":"P$it"}""" }
        val import = StreamBadgeRulesParser.parse("https://example.com/many.json", """{"filters":[$filters]}""")

        assertEquals(RegexGuard.MAX_BADGE_FILTERS, import.filters.size)
    }

    @Test
    fun `disabled filters never push an enabled one out`() {
        val disabled = (1..RegexGuard.MAX_BADGE_FILTERS).joinToString(",") { """{"name":"D$it","pattern":"P$it","isEnabled":false}""" }
        val import = StreamBadgeRulesParser.parse("https://example.com/mixed.json", """{"filters":[$disabled,{"name":"On","pattern":"X"}]}""")

        assertTrue(import.filters.any { it.name == "On" && it.isEnabled })
    }

    @Test
    fun `measures a pack as escaped into the settings document`() {
        // About 100 KB as plain JSON, but each backslash doubles twice once stored.
        val pattern = "\\\\".repeat(220)
        val filters = (1..200).joinToString(",") { """{"name":"B$it","pattern":"$pattern"}""" }

        val error = runCatching {
            StreamBadgeRulesParser.parse("https://example.com/escapes.json", """{"filters":[$filters]}""")
        }.exceptionOrNull()

        assertTrue(error?.message.orEmpty().contains("too large"))
    }

    @Test
    fun `refuses a pack too large to sync`() {
        val longUrl = "https://cdn.example/" + "x".repeat(900)
        val filters = (1..250).joinToString(",") { """{"name":"B$it","pattern":"P$it","imageURL":"$longUrl"}""" }

        val error = runCatching {
            StreamBadgeRulesParser.parse("https://example.com/huge.json", """{"filters":[$filters]}""")
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message!!.contains("too large"))
    }

    @Test
    fun `normalizes imports with one active source and import limit`() {
        val rules = StreamBadgeRules(
            imports = listOf(
                badgeImport("one", active = false),
                badgeImport("two", active = true),
                badgeImport("three", active = true),
                badgeImport("four", active = false)
            )
        ).normalized()

        assertEquals(3, rules.imports.size)
        assertEquals(listOf(false, true, false), rules.imports.map { it.isActive })
    }

    @Test
    fun `serializes active import state for web clients`() {
        val rules = StreamBadgeRules(
            imports = listOf(
                badgeImport("one", active = true),
                badgeImport("two", active = false)
            )
        ).normalized()

        val json = Json.encodeToString(StreamBadgeRules.serializer(), rules)

        assertTrue(json.contains("\"isActive\":true"))
        assertTrue(json.contains("\"isActive\":false"))
    }

    @Test
    fun `reads legacy active import state name`() {
        val rules = relaxedJson.decodeFromString<StreamBadgeRules>(
            """
            {
              "imports": [
                {
                  "sourceUrl": "one",
                  "active": false,
                  "filters": [
                    {"name": "One", "pattern": "One"}
                  ]
                },
                {
                  "sourceUrl": "two",
                  "active": true,
                  "filters": [
                    {"name": "Two", "pattern": "Two"}
                  ]
                }
              ]
            }
            """.trimIndent()
        ).normalized()

        assertEquals(listOf(false, true), rules.imports.map { it.isActive })
    }

    @Test
    fun `matches active badge filters against stream metadata`() {
        val stream = clientResolveStream()
        val rules = StreamBadgeRules(
            imports = listOf(
                badgeImport("inactive", active = false, name = "Inactive", pattern = "Movie"),
                StreamBadgeImport(
                    sourceUrl = "active",
                    isActive = true,
                    filters = listOf(
                        StreamBadgeFilter(name = "Dolby Vision", pattern = "DV", imageURL = "https://cdn/dv.png"),
                        StreamBadgeFilter(name = "Atmos", pattern = "Atmos", imageURL = "https://cdn/atmos.png"),
                        StreamBadgeFilter(name = "Disabled", pattern = "Movie", isEnabled = false)
                    )
                )
            )
        )

        val badges = StreamBadgeMatcher.matchedBadges(stream, StreamBadgeMatcher.compile(rules))

        assertEquals(listOf("Dolby Vision", "Atmos"), badges.map { it.name })
    }

    @Test
    fun `matches badge filters against regular addon streams`() {
        val stream = Stream(
            name = "Movie 2026 2160p WEB-DL DV Atmos",
            title = "Movie",
            description = "Movie.2026.2160p.WEB-DL.DV.Atmos.mkv",
            url = "https://example.com/movie.mkv",
            ytId = null,
            infoHash = null,
            fileIdx = null,
            externalUrl = null,
            behaviorHints = null,
            addonName = "Addon",
            addonLogo = null
        )
        val rules = StreamBadgeRules(
            imports = listOf(
                StreamBadgeImport(
                    sourceUrl = "https://example.com/badges.json",
                    filters = listOf(
                        StreamBadgeFilter(name = "Dolby Vision", pattern = "DV", imageURL = "https://cdn/dv.png"),
                        StreamBadgeFilter(name = "Atmos", pattern = "Atmos", imageURL = "https://cdn/atmos.png")
                    )
                )
            )
        )

        val badges = StreamBadgeMatcher.matchedBadges(stream, StreamBadgeMatcher.compile(rules))

        assertEquals(listOf("Dolby Vision", "Atmos"), badges.map { it.name })
    }

    @Test
    fun `named groups and text past ASCII still find their badge`() {
        val stream = Stream(
            name = "Movie 2160p İİ",
            title = "Movie",
            description = null,
            url = "https://example.com/movie.mkv",
            ytId = null,
            infoHash = null,
            fileIdx = null,
            externalUrl = null,
            behaviorHints = null,
            addonName = "Addon",
            addonLogo = null
        )
        val rules = StreamBadgeRules(
            imports = listOf(
                StreamBadgeImport(
                    sourceUrl = "https://example.com/badges.json",
                    filters = listOf(
                        StreamBadgeFilter(name = "4K", pattern = "(?<quality>2160p)"),
                        StreamBadgeFilter(name = "Dotted", pattern = "İİ")
                    )
                )
            )
        )

        val badges = StreamBadgeMatcher.matchedBadges(stream, StreamBadgeMatcher.compile(rules))

        assertEquals(listOf("4K", "Dotted"), badges.map { it.name })
    }

    private fun badgeImport(
        sourceUrl: String,
        active: Boolean,
        name: String = "Badge",
        pattern: String = "Badge"
    ): StreamBadgeImport =
        StreamBadgeImport(
            sourceUrl = sourceUrl,
            isActive = active,
            filters = listOf(StreamBadgeFilter(name = name, pattern = pattern))
        )

    private fun clientResolveStream(): Stream =
        Stream(
            name = "Movie 2026 DV Atmos",
            title = "Movie",
            description = null,
            url = "https://stream.example/movie.mkv",
            ytId = null,
            infoHash = "abc123",
            fileIdx = 0,
            externalUrl = null,
            behaviorHints = StreamBehaviorHints(
                notWebReady = null,
                bingeGroup = null,
                countryWhitelist = null,
                proxyHeaders = null,
                filename = "Movie.2026.DV.Atmos.mkv"
            ),
            addonName = "Fusion",
            addonLogo = null,
            clientResolve = StreamClientResolve(
                type = "debrid",
                infoHash = "abc123",
                fileIdx = 0,
                torrentName = "Movie.2026.DV.Atmos",
                filename = "Movie.2026.DV.Atmos.mkv",
                stream = StreamClientResolveStream(
                    raw = StreamClientResolveRaw(
                        torrentName = "Movie.2026.DV.Atmos",
                        filename = "Movie.2026.DV.Atmos.mkv",
                        parsed = StreamClientResolveParsed(
                            rawTitle = "Movie",
                            parsedTitle = "Movie",
                            resolution = "2160p",
                            quality = "WEB-DL",
                            hdr = listOf("DV"),
                            codec = "HEVC",
                            audio = listOf("Atmos"),
                            channels = listOf("5.1"),
                            languages = listOf("en"),
                            group = "Fetch",
                            edition = null
                        )
                    )
                )
            )
        )

    private fun fusionPayload(): String =
        """
        {
          "filters": [
            {
              "id": "dv",
              "groupId": "quality",
              "name": "Dolby Vision",
              "pattern": "DV",
              "imageURL": "https://cdn.example/dv.png",
              "tagColor": "#102030",
              "tagStyle": "filled",
              "textColor": "#ffffff",
              "borderColor": "#405060"
            },
            {
              "id": "atmos",
              "groupId": "quality",
              "name": "Atmos",
              "pattern": "Atmos",
              "imageURL": "https://cdn.example/atmos.png"
            },
            {
              "id": "blank",
              "groupId": "quality",
              "name": "",
              "pattern": "Ignored"
            }
          ],
          "groups": [
            {
              "id": "quality",
              "name": "Quality",
              "color": "#ffffff"
            }
          ]
        }
        """.trimIndent()

    private companion object {
        val relaxedJson = Json {
            ignoreUnknownKeys = true
        }
    }
}
