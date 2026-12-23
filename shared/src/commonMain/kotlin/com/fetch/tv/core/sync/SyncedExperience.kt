package com.fetch.tv.core.sync

import com.fetch.tv.domain.model.ExperienceMode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Experience mode as a profile's synced settings carry it (`experience_settings.mode`, an
 * [ExperienceMode] name), for the clients that follow the Android TV's settings: Essential shows
 * fewer settings and never changes a saved one (docs/essential-mode.md). A profile without a mode,
 * or with one this build doesn't know, reads as Advanced, so nobody loses a setting they had.
 */
object SyncedExperience {
    const val FEATURE = "experience_settings"
    const val MODE = "mode"

    fun mode(settings: JsonObject?): ExperienceMode {
        val stored = (((settings?.get("features") as? JsonObject)?.get(FEATURE) as? JsonObject)?.get(MODE) as? JsonObject)?.get("value")
        val name = (stored as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        return ExperienceMode.entries.firstOrNull { it.name == name } ?: ExperienceMode.ADVANCED
    }

    fun isEssential(settings: JsonObject?): Boolean = mode(settings) == ExperienceMode.ESSENTIAL

    /** [settings] with [mode]; everything else stays as it was. */
    fun withMode(settings: JsonObject, mode: ExperienceMode): JsonObject {
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val feature = features[FEATURE] as? JsonObject ?: JsonObject(emptyMap())
        val entry = buildJsonObject { put("type", "string"); put("value", mode.name) }
        return JsonObject(settings + ("features" to JsonObject(features + (FEATURE to JsonObject(feature + (MODE to entry))))))
    }
}
