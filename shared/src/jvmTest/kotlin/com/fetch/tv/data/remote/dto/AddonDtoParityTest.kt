package com.fetch.tv.data.remote.dto

import com.squareup.moshi.Moshi
import kotlinx.serialization.KSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import com.fetch.tv.data.remote.dto.legacy.AddonManifestDto as LegacyAddonManifestDto
import com.fetch.tv.data.remote.dto.legacy.CatalogResponseDto as LegacyCatalogResponseDto
import com.fetch.tv.data.remote.dto.legacy.MetaResponseDto as LegacyMetaResponseDto
import com.fetch.tv.data.remote.dto.legacy.StreamResponseDto as LegacyStreamResponseDto
import com.fetch.tv.data.remote.dto.legacy.SubtitleResponseDto as LegacySubtitleResponseDto

/**
 * The addon DTOs on kotlinx.serialization ([addonJson]) against the Moshi ones they replaced
 * (`legacy/`, kept verbatim): for every saved addon response and every awkward input below, both
 * read the same value (compared by `toString()`, which data classes of the same names share) or
 * both refuse it. A difference that is deliberate is listed in [KNOWN_DIFFERENCES] with the reason.
 *
 * Plan 026 keeps this until the desktop app has shipped a release on the common addon client.
 */
class AddonDtoParityTest {

    private val moshi = Moshi.Builder().build()

    @Test
    fun manifestsMatchMoshi() = assertParity(
        "manifest", LegacyAddonManifestDto::class.java, AddonManifestDto.serializer(),
        fixtures("addons/manifest") + MANIFEST_CASES
    )

    @Test
    fun catalogsMatchMoshi() = assertParity(
        "catalog", LegacyCatalogResponseDto::class.java, CatalogResponseDto.serializer(),
        fixtures("addons/catalog") + CATALOG_CASES
    )

    @Test
    fun metasMatchMoshi() = assertParity(
        "meta", LegacyMetaResponseDto::class.java, MetaResponseDto.serializer(),
        fixtures("addons/meta") + META_CASES
    )

    @Test
    fun streamsMatchMoshi() = assertParity(
        "stream", LegacyStreamResponseDto::class.java, StreamResponseDto.serializer(),
        fixtures("streams") + STREAM_CASES
    )

    @Test
    fun subtitlesMatchMoshi() = assertParity(
        "subtitles", LegacySubtitleResponseDto::class.java, SubtitleResponseDto.serializer(),
        fixtures("addons/subtitles") + SUBTITLE_CASES
    )

    @Test
    fun theSavedResponsesAreThere() {
        // A moved resource folder would otherwise leave the parity tests checking only the cases below.
        assertTrue(fixtures("addons/manifest").size >= 5)
        assertTrue(fixtures("addons/catalog").size >= 3)
        assertTrue(fixtures("addons/meta").size >= 3)
        assertTrue(fixtures("streams").size >= 15)
        assertTrue(fixtures("addons/subtitles").isNotEmpty())
    }

    /** Every input where kotlinx reads something other than Moshi did, beyond [KNOWN_DIFFERENCES], in one failure. */
    private fun <L, N> assertParity(kind: String, legacy: Class<L>, current: KSerializer<N>, inputs: List<Pair<String, String>>) {
        val adapter = moshi.adapter(legacy)
        val mismatches = inputs.mapNotNull { (name, json) ->
            val moshiRead = readOrRefused { adapter.fromJson(json) }
            val kotlinxRead = readOrRefused { addonJson.decodeFromString(current, json) }
            val expected = KNOWN_DIFFERENCES["$kind:$name"]?.invoke(moshiRead) ?: moshiRead
            if (expected == kotlinxRead) null else "$kind $name:\n  Moshi:   $moshiRead\n  kotlinx: $kotlinxRead"
        }
        assertEquals("", mismatches.joinToString("\n"))
    }

    private fun readOrRefused(read: () -> Any?): String = try {
        read()?.toString() ?: "null"
    } catch (e: Exception) {
        REFUSED
    }

    private fun fixtures(dir: String): List<Pair<String, String>> {
        val root = javaClass.classLoader.getResource(dir)?.let { File(it.toURI()) } ?: return emptyList()
        return root.walkTopDown().filter { it.isFile && it.extension == "json" }.sortedBy { it.path }
            .map { it.relativeTo(root).path to it.readText() }.toList()
    }

    private companion object {
        const val REFUSED = "<refused>"

        /** "kind:case" to how kotlinx's answer differs from Moshi's, each with why. */
        val KNOWN_DIFFERENCES: Map<String, (String) -> String> = mapOf(
            // A `null` entry in a list or map whose type can't hold one is dropped (see addonJson).
            // Moshi kept it against the Kotlin type, so it crashed or showed "null" wherever used.
            "manifest:null in resources" to { it.replace("resources=[catalog, null]", "resources=[catalog]") },
            "catalog:genres with null" to { it.replace("genres=[Drama, null]", "genres=[Drama]") },
            "stream:null stream" to { it.replace("streams=[null]", "streams=[]") },
            "stream:null header" to { it.replace("request={User-Agent=null}", "request={}") },
            "stream:null in sources" to { it.replace("sources=[tracker:udp://x, null]", "sources=[tracker:udp://x]") },
            "subtitles:null entry" to { it.replace("subtitles=[null]", "subtitles=[]") },
            // A body of `null`: Moshi read null and both apps reported an empty response; kotlinx
            // refuses it, which both apps report as an error. A failed request either way.
            "manifest:null document" to { REFUSED },
            "stream:null document" to { REFUSED }
        )

        val MANIFEST_CASES = listOf(
            "minimal" to """{"id":"a","name":"A","version":"1.0.0"}""",
            "missing id" to """{"name":"A","version":"1.0.0"}""",
            "null id" to """{"id":null,"name":"A","version":"1.0.0"}""",
            "numeric version" to """{"id":"a","name":"A","version":1}""",
            "decimal version" to """{"id":"a","name":"A","version":1.50}""",
            "boolean version" to """{"id":"a","name":"A","version":true}""",
            "null catalogs" to """{"id":"a","name":"A","version":"1","catalogs":null}""",
            "null types" to """{"id":"a","name":"A","version":"1","types":null}""",
            "mixed resources" to """{"id":"a","name":"A","version":"1","resources":["catalog",{"name":"meta","types":["movie"],"idPrefixes":["tt"]},3,true]}""",
            "null in resources" to """{"id":"a","name":"A","version":"1","resources":["catalog",null]}""",
            "catalog extras" to """{"id":"a","name":"A","version":"1","catalogs":[{"type":"movie","id":"top","name":"Top","extra":[{"name":"genre","options":["Action"],"isRequired":false},{"name":"skip"}],"pageSize":"100","showInHome":true}]}""",
            "string showInHome" to """{"id":"a","name":"A","version":"1","catalogs":[{"type":"movie","id":"top","name":"Top","showInHome":"true"}]}""",
            "catalog without name" to """{"id":"a","name":"A","version":"1","catalogs":[{"type":"movie","id":"top"}]}""",
            "string configVersion" to """{"id":"a","name":"A","version":"1","configVersion":"12"}""",
            "float configVersion" to """{"id":"a","name":"A","version":"1","configVersion":12.0}""",
            "fractional configVersion" to """{"id":"a","name":"A","version":"1","configVersion":12.5}""",
            "huge timestamp" to """{"id":"a","name":"A","version":"1","_timestamp":9007199254740993}""",
            "exponent timestamp" to """{"id":"a","name":"A","version":"1","_timestamp":1.7e12}""",
            "behaviorHints as string" to """{"id":"a","name":"A","version":"1","behaviorHints":"x"}""",
            "unknown keys" to """{"id":"a","name":"A","version":"1","contactEmail":"x","addonCatalogs":[{"type":"other"}],"x":{"y":[1,2]}}""",
            "trailing garbage" to """{"id":"a","name":"A","version":"1"} x""",
            "empty" to "",
            "array" to "[]",
            "null document" to "null"
        )

        val CATALOG_CASES = listOf(
            "empty" to "{}",
            "null metas" to """{"metas":null}""",
            "null entry" to """{"metas":[null,{"id":"tt1","type":"movie","name":"A"}]}""",
            "numeric fields" to """{"metas":[{"id":123,"type":"movie","name":456,"imdbRating":7.5,"releaseInfo":2019,"runtime":120}]}""",
            "director shapes" to """{"metas":[{"id":"a","director":"X"},{"id":"b","director":["X","Y"]},{"id":"c","director":{"name":"X"}},{"id":"d","director":5},{"id":"e","director":null},{"id":"f","writer":[1,true,null,"x"]}]}""",
            "genres with a number" to """{"metas":[{"id":"a","genres":["Drama",7]}]}""",
            "genres with null" to """{"metas":[{"id":"a","genres":["Drama",null]}]}""",
            "links" to """{"metas":[{"id":"a","links":[{"name":"N","category":"Genres","url":"u"},{"url":"u"},{}]}]}""",
            "boolean name" to """{"metas":[{"id":"a","name":false}]}""",
            "object name" to """{"metas":[{"id":"a","name":{"en":"A"}}]}""",
            "metas not a list" to """{"metas":{"id":"a"}}"""
        )

        val META_CASES = listOf(
            "minimal" to """{"meta":{"id":"tt1","type":"movie","name":"A"}}""",
            "no meta" to "{}",
            "null meta" to """{"meta":null}""",
            "missing name" to """{"meta":{"id":"tt1","type":"movie"}}""",
            "numeric id" to """{"meta":{"id":1376,"type":"anime","name":"A"}}""",
            "cast shapes" to """{"meta":{"id":"a","type":"movie","name":"A","cast":["X","Y"],"director":"Z","writers":[{"name":"W"}]}}""",
            "videos" to """{"meta":{"id":"a","type":"series","name":"A","videos":[{"id":"a:1:1","season":"1","episode":1.0,"number":2,"released":"2008-01-20T00:00:00.000Z","available":true},{"id":"a:1:2","season":1,"episode":"two"}]}}""",
            "video without id" to """{"meta":{"id":"a","type":"series","name":"A","videos":[{"season":1,"episode":1}]}}""",
            "string available" to """{"meta":{"id":"a","type":"series","name":"A","videos":[{"id":"x","available":"true"}]}}""",
            "fractional episode" to """{"meta":{"id":"a","type":"series","name":"A","videos":[{"id":"x","episode":1.5}]}}""",
            "app extras" to """{"meta":{"id":"a","type":"movie","name":"A","app_extras":{"cast":[{"name":"X","tmdbId":"12"},{"character":"C"}],"releaseDates":{"results":[{"iso_3166_1":"US","release_dates":[{"certification":"R","type":3}]}]}}}}""",
            "release country without code" to """{"meta":{"id":"a","type":"movie","name":"A","app_extras":{"releaseDates":{"results":[{"release_dates":[]}]}}}}""",
            "trailers" to """{"meta":{"id":"a","type":"movie","name":"A","trailers":[{"source":"yt1","type":"Trailer"}],"trailerStreams":[{"ytId":"yt1","title":"T"}]}}""",
            "has flags as strings" to """{"meta":{"id":"a","type":"movie","name":"A","_hasPoster":"true"}}""",
            "has flags as numbers" to """{"meta":{"id":"a","type":"movie","name":"A","_hasPoster":1}}""",
            "streams in a video" to """{"meta":{"id":"a","type":"series","name":"A","videos":[{"id":"x","streams":[{"url":"u","fileIdx":"0"}]}]}}"""
        )

        val STREAM_CASES = listOf(
            "empty" to "{}",
            "null streams" to """{"streams":null}""",
            "no streams" to """{"streams":[]}""",
            "null stream" to """{"streams":[null]}""",
            "numeric name" to """{"streams":[{"name":12,"title":1.50,"description":-0,"url":"u"}]}""",
            "exponent name" to """{"streams":[{"name":1E2,"url":"u"}]}""",
            "boolean title" to """{"streams":[{"title":true,"url":"u"}]}""",
            "fileIdx forms" to """{"streams":[{"fileIdx":"3"},{"fileIdx":3.0},{"fileIdx":1e1},{"fileIdx":-0},{"fileIdx":" 4"}]}""",
            "fractional fileIdx" to """{"streams":[{"fileIdx":3.5}]}""",
            "string fractional fileIdx" to """{"streams":[{"fileIdx":"3.5"}]}""",
            "fileIdx overflow" to """{"streams":[{"fileIdx":2147483648}]}""",
            "fileIdx as text" to """{"streams":[{"fileIdx":"abc"}]}""",
            "boolean fileIdx" to """{"streams":[{"fileIdx":true}]}""",
            "videoSize forms" to """{"streams":[{"behaviorHints":{"videoSize":"123456789012"}},{"behaviorHints":{"videoSize":1.23456789012E11}},{"behaviorHints":{"videoSize":9007199254740993}}]}""",
            "fractional videoSize" to """{"streams":[{"behaviorHints":{"videoSize":12.5}}]}""",
            "audioDelayMs forms" to """{"streams":[{"behaviorHints":{"audioDelayMs":"12.5"}},{"behaviorHints":{"audioDelayMs":-40}},{"behaviorHints":{"audioDelayMs":"1e3"}}]}""",
            "audioDelayMs NaN" to """{"streams":[{"behaviorHints":{"audioDelayMs":"NaN"}}]}""",
            "string notWebReady" to """{"streams":[{"behaviorHints":{"notWebReady":"true"}}]}""",
            "numeric notWebReady" to """{"streams":[{"behaviorHints":{"notWebReady":1}}]}""",
            "proxy headers" to """{"streams":[{"url":"u","behaviorHints":{"proxyHeaders":{"request":{"User-Agent":"x","X-Num":5},"response":{}}}}]}""",
            "null header" to """{"streams":[{"url":"u","behaviorHints":{"proxyHeaders":{"request":{"User-Agent":null}}}}]}""",
            "sources" to """{"streams":[{"infoHash":"abc","sources":["tracker:udp://x",7]}]}""",
            "null in sources" to """{"streams":[{"infoHash":"abc","sources":["tracker:udp://x",null]}]}""",
            "subtitles" to """{"streams":[{"url":"u","subtitles":[{"id":"1","url":"s","lang":"eng","hi":true},{"id":2},{"lang":null}]}]}""",
            "client resolve" to """{"streams":[{"clientResolve":{"type":"debrid","fileIdx":"1","isCached":true,"stream":{"raw":{"parsed":{"resolution":"2160p","hdr":["DV","HDR10"],"audio":["Atmos"]}}}}}]}""",
            "unknown keys" to """{"streams":[{"url":"u","x":{"y":1},"behaviorHints":{"z":[1]}}],"cacheMaxAge":3600}""",
            "trailing garbage" to """{"streams":[]}}""",
            "comments" to "{/*c*/\"streams\":[]}",
            "single quotes" to "{'streams':[]}",
            "unquoted key" to "{streams:[]}",
            "empty" to "",
            "null document" to "null"
        )

        val SUBTITLE_CASES = listOf(
            "empty" to "{}",
            "basic" to """{"subtitles":[{"id":"1","url":"u","lang":"eng"},{"id":2,"language":"fre","hearing_impaired":false}]}""",
            "string hi" to """{"subtitles":[{"id":"1","hi":"true"}]}""",
            "headers" to """{"subtitles":[{"id":"1","headers":{"Referer":"x","N":1}}]}""",
            "null entry" to """{"subtitles":[null]}"""
        )
    }
}
