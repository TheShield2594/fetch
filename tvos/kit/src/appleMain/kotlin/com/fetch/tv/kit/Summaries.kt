package com.fetch.tv.kit

import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.MetaPreview

/** An installed addon as the Apple TV app shows it. */
class AddonSummary(
    val id: String,
    val name: String,
    val logo: String?,
    /** The address it was installed from; the app stores these to reinstall at launch. */
    val manifestUrl: String,
    val catalogs: List<CatalogSummary>
)

/** One of an addon's catalogs; pass it back to [FetchKit.catalog] to load a page. */
class CatalogSummary(
    val addonId: String,
    /** The addon's own type string ("movie", "series", "tv", …). */
    val type: String,
    val id: String,
    val name: String
)

/** A title on a catalog page. */
class MetaSummary(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val releaseInfo: String?
)

internal fun Addon.toSummary(manifestUrl: String) = AddonSummary(
    id = id,
    name = displayName,
    logo = logo,
    manifestUrl = manifestUrl,
    catalogs = catalogs.map { it.toSummary(id) }
)

internal fun CatalogDescriptor.toSummary(addonId: String) = CatalogSummary(addonId, apiType, id, name)

internal fun MetaPreview.toSummary() = MetaSummary(id, rawType, name, poster, releaseInfo)
