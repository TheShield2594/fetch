package com.fetch.tv.data.remote.dto.trakt

import kotlinx.serialization.json.Json

/**
 * How Trakt's answers are read and its request bodies written, by every app (#1446, plan 026).
 *
 * The DTOs were Moshi's for years, so these keep Moshi's rules, as [com.fetch.tv.data.remote.dto.addonJson]
 * does for addons: unknown keys are skipped; a missing nullable field is null; numbers and strings
 * are read leniently (the `Moshi*Serializer`s); a `null` inside a list is dropped. Bodies are
 * written as Moshi wrote them: defaults included (`grant_type`), nulls left out.
 * `TraktDtoParityTest` holds this to Moshi.
 */
val traktJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}
