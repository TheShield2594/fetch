package com.fetch.tv.data.remote.dto.trakt

import com.squareup.moshi.Moshi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Trakt DTOs on kotlinx.serialization ([traktJson]) against the Moshi ones they replaced
 * (`legacy/trakt`, kept verbatim), for every DTO class.
 *
 * The inputs are made from each class's own shape: one answer with every field set, one with only
 * the fields that have no default, and from the full one, every field left out, every field
 * `null`, and every value swapped for an awkward one (a number as a string, `12.0`, `1e1`, a
 * fraction, the wrong type, a boolean as a string), plus unknown keys. For each, both readers give
 * the same value (compared by `toString()`, which data classes of the same names share) or both
 * refuse it. Values both read are written back by both, and must make the same JSON: Moshi wrote
 * defaults and left nulls out, and the Android TV app's requests depend on that (`grant_type`).
 *
 * Two deliberate differences, as for the addon DTOs:
 * - a `null` inside a list field is dropped ([com.fetch.tv.data.remote.dto.SkipNullsListSerializer]);
 *   Moshi let it through. That case has its own test.
 * - a bare `null` document is refused; Moshi read it as no answer. Trakt never sends one (an
 *   empty 204 never reaches the reader).
 */
class TraktDtoParityTest {

    private val moshi = Moshi.Builder().build()
    private val plain = Json { prettyPrint = false }

    private class Case(val dto: String, val label: String, val json: String)

    @Test
    fun everyDtoReadsAndWritesAsMoshiDid() {
        val failures = mutableListOf<String>()
        var compared = 0
        for (name in DTOS) {
            val legacy = Class.forName("com.fetch.tv.data.remote.dto.legacy.trakt.$name")
            @Suppress("UNCHECKED_CAST")
            val current = serializer(Class.forName("com.fetch.tv.data.remote.dto.trakt.$name")) as KSerializer<Any>
            for (case in cases(name, current.descriptor)) {
                compared++
                val old = runCatching { moshi.adapter(legacy).fromJson(case.json) }
                val new = runCatching { traktJson.decodeFromString(current, case.json) }
                when {
                    old.isFailure && new.isFailure -> Unit
                    case.json == "null" && old.getOrNull() == null && new.isFailure -> Unit
                    old.isFailure -> failures += "$name ${case.label}: Moshi refused, kotlinx read ${new.getOrNull()}"
                    new.isFailure -> failures += "$name ${case.label}: kotlinx refused (${new.exceptionOrNull()?.message?.lineSequence()?.first()}), Moshi read ${old.getOrNull()}"
                    old.getOrNull().toString() != new.getOrNull().toString() ->
                        failures += "$name ${case.label}: Moshi ${old.getOrNull()} / kotlinx ${new.getOrNull()}"
                    else -> {
                        @Suppress("UNCHECKED_CAST")
                        val written = (moshi.adapter(legacy) as com.squareup.moshi.JsonAdapter<Any>).toJson(old.getOrNull())
                        val rewritten = traktJson.encodeToString(current, new.getOrNull()!!)
                        if (plain.parseToJsonElement(written) != plain.parseToJsonElement(rewritten)) {
                            failures += "$name ${case.label}: Moshi wrote $written / kotlinx wrote $rewritten"
                        }
                    }
                }
            }
        }
        assertTrue("Only $compared cases", compared > 2_000)
        assertTrue(failures.take(25).joinToString("\n", prefix = "${failures.size} differences:\n"), failures.isEmpty())
    }

    @Test
    fun aNullInsideAListIsDropped() {
        val shows = traktJson.decodeFromString(
            TraktWatchedShowItemDto.serializer(),
            """{"show":{"title":"Breaking Bad","ids":{"imdb":"tt0903747"}},"seasons":[null,{"number":1},null]}"""
        ).seasons
        assertEquals(listOf(1), shows?.map { it.number })
        val genres = traktJson.decodeFromString(TraktMovieDto.serializer(), """{"title":"x","genres":["drama",null]}""").genres
        assertEquals(listOf("drama"), genres)
    }

    @Test
    fun requestsAreWrittenAsTheAndroidAppSentThem() {
        val refresh = traktJson.encodeToString(
            TraktRefreshTokenRequestDto.serializer(),
            TraktRefreshTokenRequestDto(refreshToken = "r", clientId = "c", redirectUri = "urn:ietf:wg:oauth:2.0:oob")
        )
        assertEquals(
            """{"refresh_token":"r","client_id":"c","redirect_uri":"urn:ietf:wg:oauth:2.0:oob","grant_type":"refresh_token"}""",
            refresh
        )
    }

    // --- Making the cases ---

    private fun cases(name: String, descriptor: SerialDescriptor): List<Case> {
        val full = sample(descriptor, depth = 0, minimal = false)
        val minimal = sample(descriptor, depth = 0, minimal = true)
        val out = mutableListOf(
            Case(name, "full", full.toString()),
            Case(name, "only required", minimal.toString()),
            Case(name, "unknown keys", (full as JsonObject).plus("zz_unknown" to JsonPrimitive("x")).let(::JsonObject).toString()),
            Case(name, "empty object", "{}"),
            Case(name, "null document", "null"),
            Case(name, "an array", "[]"),
        )
        mutations(full, descriptor, "").forEach { (label, json) -> out += Case(name, label, json.toString()) }
        return out
    }

    /** An answer with every field set ([minimal]: only those without a default), by the class's shape. */
    private fun sample(d: SerialDescriptor, depth: Int, minimal: Boolean): JsonElement {
        if (d.serialName.startsWith("kotlinx.serialization.json.JsonObject")) return JsonObject(emptyMap())
        return when (d.kind) {
            StructureKind.CLASS -> JsonObject(
                (0 until d.elementsCount)
                    .filter { !minimal || !d.isElementOptional(it) }
                    .filter { depth < 4 || !d.isElementOptional(it) }
                    .associate { d.getElementName(it) to sample(d.getElementDescriptor(it), depth + 1, minimal) }
            )
            StructureKind.LIST -> JsonArray(listOf(sample(d.getElementDescriptor(0), depth + 1, minimal)))
            StructureKind.MAP -> JsonObject(emptyMap())
            PrimitiveKind.STRING -> JsonPrimitive("s")
            PrimitiveKind.INT, PrimitiveKind.SHORT, PrimitiveKind.BYTE -> JsonPrimitive(7)
            PrimitiveKind.LONG -> JsonPrimitive(9L)
            PrimitiveKind.FLOAT -> JsonPrimitive(2.5)
            PrimitiveKind.DOUBLE -> JsonPrimitive(1.5)
            PrimitiveKind.BOOLEAN -> JsonPrimitive(true)
            else -> error("No sample for ${d.serialName} (${d.kind})")
        }
    }

    /** [element] with one change at a time, anywhere in it, labelled by where. */
    private fun mutations(element: JsonElement, d: SerialDescriptor, path: String): Sequence<Pair<String, JsonElement>> = sequence {
        when {
            element is JsonObject && d.kind == StructureKind.CLASS -> for (i in 0 until d.elementsCount) {
                val key = d.getElementName(i)
                val child = element[key] ?: continue
                val at = "$path.$key"
                yield("$at missing" to JsonObject(element - key))
                yield("$at null" to JsonObject(element + (key to JsonNull)))
                for ((label, changed) in mutations(child, d.getElementDescriptor(i), at)) {
                    yield(label to JsonObject(element + (key to changed)))
                }
            }
            element is JsonArray && d.kind == StructureKind.LIST && element.isNotEmpty() -> {
                yield("$path empty list" to JsonArray(emptyList()))
                yield("$path a string for the list" to JsonPrimitive("x"))
                for ((label, changed) in mutations(element[0], d.getElementDescriptor(0), "$path[0]")) {
                    yield(label to JsonArray(listOf(changed)))
                }
            }
            element is JsonObject -> Unit
            element is JsonPrimitive -> {
                AWKWARD.forEach { (label, value) -> yield("$path $label" to value) }
                yield("$path an object" to JsonObject(emptyMap()))
                yield("$path a list" to JsonArray(listOf(element)))
            }
        }
    }

    private companion object {
        val AWKWARD = listOf(
            "number as text" to JsonPrimitive("12"),
            "whole double" to JsonPrimitive(12.0),
            "exponent" to Json.parseToJsonElement("1e1"),
            "fraction" to JsonPrimitive(12.5),
            "fraction as text" to JsonPrimitive("12.5"),
            "negative" to JsonPrimitive(-3),
            "huge" to Json.parseToJsonElement("1e40"),
            "words" to JsonPrimitive("hello"),
            "empty text" to JsonPrimitive(""),
            "true" to JsonPrimitive(true),
            "true as text" to JsonPrimitive("true"),
        )

        val DTOS = listOf(
            "TraktDeviceCodeRequestDto", "TraktDeviceCodeResponseDto", "TraktDeviceTokenRequestDto", "TraktRefreshTokenRequestDto",
            "TraktRevokeRequestDto", "TraktTokenResponseDto", "TraktUserSettingsResponseDto", "TraktUserStatsResponseDto",
            "TraktUserStatsCategoryDto", "TraktUserDto", "TraktCommentDto", "TraktCommentUserStatsDto", "TraktCommentUserDto",
            "TraktSearchResultDto", "TraktListIdsDto", "TraktListSummaryDto", "TraktListImagesDto", "TraktProminentListDto",
            "TraktCreateOrUpdateListRequestDto", "TraktReorderListsRequestDto", "TraktReorderListsResponseDto", "TraktListItemDto",
            "TraktListSeasonDto", "TraktListPersonDto", "TraktListItemsMutationRequestDto", "TraktListMovieRequestItemDto",
            "TraktListShowRequestItemDto", "TraktListItemsMutationResponseDto", "TraktListMutationCountDto",
            "TraktListMutationNotFoundDto", "TraktListMutationSummaryDto", "TraktIdsDto", "TraktMovieDto", "TraktShowDto",
            "TraktImagesDto", "TraktSeasonDto", "TraktEpisodeDto", "TraktCalendarShowDto", "TraktRatingsRequestDto",
            "TraktRatingItemDto", "TraktRatedItemDto", "TraktScrobbleRequestDto", "TraktScrobbleResponseDto",
            "TraktLastActivitiesResponseDto", "TraktLastActivitiesMediaDto", "TraktPlaybackItemDto", "TraktWatchedMovieItemDto",
            "TraktWatchedShowItemDto", "TraktWatchedShowSeasonDto", "TraktWatchedShowEpisodeDto", "TraktUserEpisodeHistoryItemDto",
            "TraktShowProgressResponseDto", "TraktShowSeasonProgressDto", "TraktShowEpisodeProgressDto",
            "TraktHistoryRemoveRequestDto", "TraktHistoryShowRemoveDto", "TraktHistorySeasonRemoveDto",
            "TraktHistoryEpisodeRemoveDto", "TraktHistoryRemoveResponseDto", "TraktHistoryRemoveCountDto",
            "TraktHistoryRemoveNotFoundDto", "TraktHistoryAddRequestDto", "TraktHistoryMovieAddDto", "TraktHistoryShowAddDto",
            "TraktHistorySeasonAddDto", "TraktHistoryEpisodeAddDto", "TraktHistoryAddResponseDto", "TraktHistoryAddNotFoundDto",
            "TraktHiddenItemDto",
        )
    }
}
