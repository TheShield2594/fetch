package com.fetch.tv.core.streams

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * The [StreamBadgeSettings] in a profile's synced settings document (`{ version, features: {
 * stream_badge_settings: { stream_badge_rules: { type: "string", value: "<json>" },
 * show_file_size_badges: { type: "boolean", value: … }, … } } }`), as the Android TV app and
 * the website's stream-list switches write them. Read the way the Android TV app reads its own
 * copy (`StreamBadgeSettingsDataStore`): rules in the current shape, or in the older one-pack
 * shape; anything missing or unreadable means its default, never an error.
 */
object SyncedStreamBadges {
    const val FEATURE = "stream_badge_settings"
    const val RULES_KEY = "stream_badge_rules"
    const val FILE_SIZE_KEY = "show_file_size_badges"
    const val ADDON_LOGO_KEY = "show_addon_logo"
    const val PLACEMENT_KEY = "stream_badge_placement"

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    fun from(settings: JsonObject): StreamBadgeSettings {
        val feature = (settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject
            ?: return StreamBadgeSettings()
        fun value(key: String): JsonPrimitive? = ((feature[key] as? JsonObject)?.get("value")) as? JsonPrimitive
        val placement = value(PLACEMENT_KEY)?.takeIf { it.isString }?.contentOrNull
        return StreamBadgeSettings(
            rules = parseRules(value(RULES_KEY)?.takeIf { it.isString }?.contentOrNull) ?: StreamBadgeRules(),
            showFileSizeBadges = value(FILE_SIZE_KEY)?.booleanOrNull ?: true,
            showAddonLogo = value(ADDON_LOGO_KEY)?.booleanOrNull ?: true,
            badgePlacement = StreamBadgePlacement.entries.firstOrNull { it.name.equals(placement, ignoreCase = true) }
                ?: StreamBadgePlacement.BOTTOM
        )
    }

    /**
     * [settings] with [rules] as its badge packs, everything else as it was: the entry the
     * website and the Android TV write, `{ type: "string", value: "<json>" }`, or none without
     * a pack, as the Android TV leaves it out.
     */
    fun with(settings: JsonObject, rules: StreamBadgeRules): JsonObject {
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val feature = features[FEATURE] as? JsonObject ?: JsonObject(emptyMap())
        val normalized = rules.normalized()
        val edited = if (normalized.hasImport) {
            feature + (RULES_KEY to buildJsonObject {
                put("type", "string")
                put("value", json.encodeToString(StreamBadgeRules.serializer(), normalized))
            })
        } else {
            feature - RULES_KEY
        }
        return JsonObject(settings + ("features" to JsonObject(features + (FEATURE to JsonObject(edited)))))
    }

    /** As `StreamBadgeSettingsDataStore.parseStreamBadgeRules` on the Android TV app. */
    internal fun parseRules(value: String?): StreamBadgeRules? {
        if (value.isNullOrBlank()) return null
        val decoded = runCatching { json.decodeFromString(StreamBadgeRules.serializer(), value).normalized() }.getOrNull()
        if (decoded?.hasImport == true) return decoded
        val legacy = runCatching { json.decodeFromString(LegacyStreamBadgeRules.serializer(), value).toBadgeRules().normalized() }
            .getOrNull()
        return legacy?.takeIf { it.hasImport } ?: decoded
    }
}

/** One badge pack, before the rules held several. */
@Serializable
private data class LegacyStreamBadgeRules(
    val sourceUrl: String = "",
    val filters: List<StreamBadgeFilter> = emptyList(),
    val groups: List<StreamBadgeGroup> = emptyList()
) {
    fun toBadgeRules() = StreamBadgeRules(
        imports = listOf(
            StreamBadgeImport(sourceUrl = sourceUrl.ifBlank { "Local badge rules" }, filters = filters, groups = groups)
        )
    )
}

/**
 * The size chip's words, as on the Android TV app: "SIZE 4.2 GB" from a gibibyte up, to one
 * decimal place, otherwise "SIZE 700 MB"; null for no size.
 */
fun streamSizeBadgeLabel(bytes: Long?): String? {
    if (bytes == null || bytes <= 0L) return null
    val gib = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    val amount = if (gib >= 1.0) {
        "${kotlin.math.round(gib * 10.0) / 10.0} GB"
    } else {
        "${kotlin.math.round(bytes.toDouble() / (1024.0 * 1024.0)).toInt()} MB"
    }
    return "SIZE $amount"
}
