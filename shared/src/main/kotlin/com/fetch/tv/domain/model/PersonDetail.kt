package com.fetch.tv.domain.model

import androidx.compose.runtime.Immutable

@Immutable
data class PersonDetail(
    val tmdbId: Int,
    val name: String,
    val biography: String?,
    val birthday: String?,
    val deathday: String?,
    val placeOfBirth: String?,
    val profilePhoto: String?,
    val knownFor: String?,
    /** Movies, newest released first, then announced, then undated. */
    val movieCredits: List<MetaPreview>,
    /** Shows, in the same order as [movieCredits]. */
    val tvCredits: List<MetaPreview>,
    /** The best-known titles across both, by popularity times vote count. */
    val knownForCredits: List<MetaPreview> = emptyList(),
    /** The character or job for a credit, keyed by "apiType:id" (#656). */
    val creditRoles: Map<String, String> = emptyMap()
)
