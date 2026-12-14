package com.fetch.tv.data.website

import com.fetch.tv.core.sync.SyncCatalogItem
import com.fetch.tv.core.sync.SyncHomeCatalogPayload
import com.fetch.tv.core.util.JsonThreeWayMerge
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * Translations between what the TV stores and what the Fetch website's addon, Home layout and
 * settings resources hold. Pure, so the rules that decide what survives a sync are testable on
 * the JVM.
 */
internal object FetchWebsiteTvMappings {

    private const val MANIFEST_SUFFIX = "/manifest.json"

    // ─── Addons ───

    /**
     * The website wants the manifest address; the TV keeps the addon's base URL. The query, which
     * some addons use for their settings, stays after the manifest path.
     */
    fun toManifestUrl(tvUrl: String): String {
        val trimmed = tvUrl.trim()
        val queryStart = trimmed.indexOf('?')
        val path = (if (queryStart >= 0) trimmed.substring(0, queryStart) else trimmed).trimEnd('/')
        val query = if (queryStart >= 0) trimmed.substring(queryStart) else ""
        val withManifest = if (path.endsWith(MANIFEST_SUFFIX, ignoreCase = true)) path else path + MANIFEST_SUFFIX
        return withManifest + query
    }

    /** The base URL the TV stores for a manifest address from the website. */
    fun toTvAddonUrl(manifestUrl: String): String {
        val trimmed = manifestUrl.trim()
        val queryStart = trimmed.indexOf('?')
        val path = if (queryStart >= 0) trimmed.substring(0, queryStart) else trimmed
        val query = if (queryStart >= 0) trimmed.substring(queryStart) else ""
        val base = if (path.endsWith(MANIFEST_SUFFIX, ignoreCase = true)) path.dropLast(MANIFEST_SUFFIX.length) else path
        return base.trimEnd('/') + query
    }

    // ─── Home layout ───

    private const val ADDON_PREFIX = "addon:"
    private const val COLLECTION_PREFIX = "collection:"

    /** `encodeURIComponent`, so a key built here is the same string the website builds. */
    fun encodeUriComponent(value: String): String {
        val out = StringBuilder()
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt() and 0xff
            val ch = c.toChar()
            if (c < 0x80 && (ch.isLetterOrDigit() || ch in "-_.!~*'()")) {
                out.append(ch)
            } else {
                out.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 0xf])
            }
        }
        return out.toString()
    }

    fun rowKey(item: SyncCatalogItem): String = if (item.isCollection) {
        COLLECTION_PREFIX + encodeUriComponent(item.collectionId)
    } else {
        ADDON_PREFIX + listOf(item.addonId, item.type, item.catalogId).joinToString(":") { encodeUriComponent(it) }
    }

    /** Rows the TV has its own entry for. Everything else on the website is the website's to place. */
    private fun isTvRow(key: String): Boolean = key.startsWith(ADDON_PREFIX) || key.startsWith(COLLECTION_PREFIX)

    /**
     * The layout to send: the TV's rows in the TV's order, with the rows only the website knows
     * (its lists, Continue Watching) kept where they were, so a push from the TV doesn't drop
     * what was placed on the website.
     *
     * The TV's payload only carries catalogs of enabled addons whose catalogs have loaded, so an
     * addon row it leaves out is kept too while that addon is still in [installedAddonIds]:
     * turning an addon off must not throw away where its rows sat or whether they were hidden.
     */
    fun toWebsiteRows(
        payload: SyncHomeCatalogPayload,
        remote: List<WebsiteHomeRow>,
        installedAddonIds: Set<String>
    ): List<WebsiteHomeRow> {
        val tvRows = payload.items.sortedBy { it.order }.map { item ->
            WebsiteHomeRow(
                key = rowKey(item),
                hidden = !item.enabled,
                title = item.customTitle.takeIf { it.isNotBlank() }
            )
        }
        val sentKeys = tvRows.mapTo(HashSet()) { it.key }
        val result = tvRows.toMutableList()
        remote.forEachIndexed { index, row ->
            val keep = !isTvRow(row.key) ||
                (row.key !in sentKeys && addonIdOf(row.key)?.let { it in installedAddonIds } == true)
            if (keep) result.add(index.coerceAtMost(result.size), row.copy(source = null, defaultTitle = null))
        }
        return result
    }

    /**
     * The layout to send, merged three ways (#1522): this TV's rows ([payload]) and the website's
     * ([remote]) against the rows both last agreed on ([base]), so a row the website hid, renamed
     * or moved since stays that way unless this TV changed the same thing. The rows only the
     * website places, and those of an addon installed here but turned off, are never taken for
     * rows this TV removed. See [FetchWebsiteListMerge].
     */
    fun mergeWebsiteRows(
        base: List<WebsiteHomeRow>,
        payload: SyncHomeCatalogPayload,
        remote: List<WebsiteHomeRow>,
        installedAddonIds: Set<String>
    ): List<WebsiteHomeRow> = FetchWebsiteListMerge.merge(
        base = normalizedRows(base),
        local = toWebsiteRows(payload, emptyList(), installedAddonIds),
        remote = normalizedRows(remote),
        key = { it.key },
        mergeEntry = { was, ours, theirs ->
            theirs.copy(
                hidden = FetchWebsiteListMerge.pick(was?.hidden, ours.hidden, theirs.hidden, was != null),
                title = FetchWebsiteListMerge.pick(was?.title, ours.title, theirs.title, was != null)
            )
        },
        keepUnsent = { row -> !isTvRow(row.key) || addonIdOf(row.key)?.let { it in installedAddonIds } == true }
    )

    /**
     * Rows as the website gave them, in the shape this TV sends: a title that is only the row's
     * own name is no title, as a row this TV hasn't renamed has none.
     */
    fun normalizedRows(rows: List<WebsiteHomeRow>): List<WebsiteHomeRow> = rows.map { row ->
        val title = row.title?.trim()?.takeIf { it.isNotEmpty() && it != row.defaultTitle }
        row.copy(title = title, source = null, defaultTitle = null)
    }

    /** The addon id an `addon:` row key names, decoded; null for any other row. */
    private fun addonIdOf(key: String): String? {
        if (!key.startsWith(ADDON_PREFIX)) return null
        val parts = key.removePrefix(ADDON_PREFIX).split(":")
        return if (parts.size == 3) decode(parts[0]) else null
    }

    /**
     * The website's layout as the TV's payload. Only addon catalogs and collections become items;
     * a catalog row takes the name it was given on the website or another device ([remoteCustomTitle]).
     */
    fun fromWebsiteRows(rows: List<WebsiteHomeRow>, local: SyncHomeCatalogPayload): SyncHomeCatalogPayload {
        val localByKey = local.items.associateBy { rowKey(it) }
        val items = rows.filter { isTvRow(it.key) }.mapNotNull { row -> itemFor(row, localByKey[row.key]) }
            .mapIndexed { index, item -> item.copy(order = index) }
        return local.copy(items = items)
    }

    /**
     * The name a catalog row was given on the website or another device: "" when it carries the
     * catalog's own name again. Null when the website doesn't say what that own name is (an older
     * server), so the name given here stands.
     */
    internal fun remoteCustomTitle(row: WebsiteHomeRow): String? {
        val default = row.defaultTitle ?: return null
        val title = row.title?.trim().orEmpty()
        return if (title.isEmpty() || title == default) "" else title
    }

    private fun itemFor(row: WebsiteHomeRow, local: SyncCatalogItem?): SyncCatalogItem? {
        val enabled = !row.hidden
        // Only catalog rows are renamed; a Home folder keeps the name it has as a folder.
        val title = if (row.key.startsWith(ADDON_PREFIX)) remoteCustomTitle(row) else null
        if (local != null) return local.copy(enabled = enabled, customTitle = title ?: local.customTitle)
        if (row.key.startsWith(COLLECTION_PREFIX)) {
            val id = decode(row.key.removePrefix(COLLECTION_PREFIX)) ?: return null
            return SyncCatalogItem(addonId = "", type = "", catalogId = "", enabled = enabled, isCollection = true, collectionId = id)
        }
        val parts = row.key.removePrefix(ADDON_PREFIX).split(":")
        if (parts.size != 3) return null
        val (addonId, type, catalogId) = parts.map { decode(it) ?: return null }
        return SyncCatalogItem(addonId = addonId, type = type, catalogId = catalogId, enabled = enabled, customTitle = title.orEmpty())
    }

    private fun decode(part: String): String? = runCatching {
        java.net.URLDecoder.decode(part.replace("+", "%2B"), Charsets.UTF_8.name())
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    // ─── Settings ───

    private const val FEATURES = "features"

    /**
     * A three-way merge of the TV's settings blob (`{ version, features: { <feature>: { <key>:
     * { type, value } } } }`), key by key:
     *
     * - a key this TV changed since the copy both sides last agreed on ([base]) takes the TV's
     *   value, a removal included — except a JSON-document setting ([JSON_DOCUMENT_KEYS]) the
     *   website changed too, which is merged field by field;
     * - every other key takes the website's, so an edit made there is kept;
     * - a feature this TV doesn't sync at all (absent from [local]) is the website's untouched,
     *   as is anything outside `features` — that is what lets a newer TV's settings survive an
     *   older one.
     *
     * With no [base] (the first sync after pairing, or after signing in again) there is no telling
     * which side changed a key, so a key the website already holds keeps the website's value: it
     * was set there, or by another device on the account (#1032). Keys only this TV has are the
     * TV's. [firstSyncDifferences] counts what the TV gives up that way, so it can say so.
     *
     * [isNotSynced] names the keys this TV leaves out of its blob on purpose (device-only and
     * credential settings): their absence from [local] says nothing, so the website's value
     * stands rather than reading as a removal.
     */
    fun mergeSettings(
        base: JsonObject?,
        local: JsonObject,
        remote: JsonObject,
        isNotSynced: (feature: String, key: String) -> Boolean = { _, _ -> false }
    ): JsonObject {
        val baseFeatures = base?.get(FEATURES) as? JsonObject
        val localFeatures = local[FEATURES] as? JsonObject ?: JsonObject(emptyMap())
        val remoteFeatures = remote[FEATURES] as? JsonObject ?: JsonObject(emptyMap())

        val mergedFeatures = buildJsonObject {
            (remoteFeatures.keys + localFeatures.keys).distinct().forEach { feature ->
                val localFeature = localFeatures[feature] as? JsonObject
                val remoteFeature = remoteFeatures[feature] as? JsonObject ?: JsonObject(emptyMap())
                if (localFeature == null) {
                    put(feature, remoteFeature)
                    return@forEach
                }
                val baseFeature = baseFeatures?.get(feature) as? JsonObject
                put(
                    feature,
                    mergeFeature(baseFeature, localFeature, remoteFeature, hasBase = base != null) { key -> isNotSynced(feature, key) }
                )
            }
        }

        return buildJsonObject {
            remote.forEach { (key, value) -> if (key != FEATURES) put(key, value) }
            local.forEach { (key, value) -> if (key != FEATURES && key !in remote) put(key, value) }
            put(FEATURES, mergedFeatures)
        }
    }

    /**
     * The keys, as `feature/key`, that a merge with no base ([mergeSettings]) takes from [remote]
     * although this TV holds a different value: the TV settings a first sync replaces.
     */
    fun firstSyncDifferences(
        local: JsonObject,
        remote: JsonObject,
        isNotSynced: (feature: String, key: String) -> Boolean = { _, _ -> false }
    ): List<String> {
        val localFeatures = local[FEATURES] as? JsonObject ?: return emptyList()
        val remoteFeatures = remote[FEATURES] as? JsonObject ?: return emptyList()
        return localFeatures.flatMap { (feature, localFeature) ->
            val remoteFeature = remoteFeatures[feature] as? JsonObject ?: return@flatMap emptyList()
            (localFeature as? JsonObject ?: return@flatMap emptyList()).mapNotNull { (key, value) ->
                val remoteValue = remoteFeature[key] ?: return@mapNotNull null
                "$feature/$key".takeIf { remoteValue != value && !isNotSynced(feature, key) }
            }
        }
    }

    private fun mergeFeature(
        base: JsonObject?,
        local: JsonObject,
        remote: JsonObject,
        hasBase: Boolean,
        isNotSynced: (String) -> Boolean
    ): JsonObject =
        buildJsonObject {
            (remote.keys + local.keys + base?.keys.orEmpty()).distinct().forEach { key ->
                val localValue: JsonElement? = local[key]
                val chosen = if (isNotSynced(key)) {
                    remote[key]
                } else if (!hasBase) {
                    remote[key] ?: localValue
                } else if (localValue != base?.get(key)) {
                    if (key in JSON_DOCUMENT_KEYS && localValue != null && remote[key] != base?.get(key)) {
                        mergeJsonDocument(base?.get(key), localValue, remote[key]) ?: localValue
                    } else {
                        localValue
                    }
                } else {
                    remote[key]
                }
                if (chosen != null) put(key, chosen)
            }
        }

    /**
     * String settings whose value is a whole JSON document. When both sides changed one since
     * [mergeSettings]' base, the documents are merged field by field ([JsonThreeWayMerge]) rather
     * than the TV's replacing the website's: a release group added here with "Prefer this next
     * time" must not drop a ranking edit made on the website.
     */
    private val JSON_DOCUMENT_KEYS = setOf("stream_ranking_rules", "stream_badge_rules")

    private const val STRING_TYPE = "string"

    /**
     * [local] and [remote] (`{ type: "string", value: "<json>" }`) merged against [base], which
     * may be absent; null when either side isn't a JSON object in a string, so the caller keeps
     * the TV's value as before.
     */
    private fun mergeJsonDocument(base: JsonElement?, local: JsonElement, remote: JsonElement?): JsonElement? {
        fun document(entry: JsonElement?): JsonObject? {
            val obj = entry as? JsonObject ?: return null
            if ((obj["type"] as? JsonPrimitive)?.contentOrNull != STRING_TYPE) return null
            val raw = (obj["value"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            return runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        }
        val localDocument = document(local) ?: return null
        val remoteDocument = document(remote) ?: return null
        val baseDocument = if (base == null) null else document(base) ?: return null
        val merged = JsonThreeWayMerge.merge(baseDocument, localDocument, remoteDocument) ?: return null
        return buildJsonObject {
            (local as JsonObject).forEach { (key, value) -> if (key != "value") put(key, value) }
            put("value", JsonPrimitive(merged.toString()))
        }
    }
}
