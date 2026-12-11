package com.fetch.desktop.sync

import com.fetch.desktop.data.DesktopSettings
import com.fetch.desktop.data.ExperienceSettings
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The desktop's share of the TV's settings blob, checked against the schema the TV app generates
 * from its own code (#1049, `web/packages/shared/src/tv-sync-schema.ts`).
 *
 * The desktop is handed a blob holding every key the TV syncs and writes back what it understood;
 * everything it writes must be a key the TV has, in the type the TV stores it as. A key renamed on
 * the TV, or a type changed, fails here rather than as a setting that quietly stops syncing.
 */
class SyncSchemaDriftTest {

    private val schema: JsonObject = run {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        val text = File(dir ?: error("No repository root"), "web/packages/shared/src/tv-sync-schema.ts").readText()
        Json.parseToJsonElement(text.substringAfter("TV_SYNC_SCHEMA: TvSyncSchema = ").substringBeforeLast(";")).jsonObject
    }

    private val features: Map<String, Map<String, String>> =
        schema["features"]!!.jsonObject.mapValues { (_, feature) ->
            feature.jsonObject["keys"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        }

    /** Keys the TV keeps on the device and ignores in a blob: another client may carry them for itself. */
    private val keptOnDevice: Map<String, Set<String>> =
        schema["features"]!!.jsonObject.mapValues { (_, feature) ->
            feature.jsonObject["keptOnDevice"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
        }

    private fun sample(feature: String, key: String, type: String): JsonElement = when {
        feature == SyncSettingsBlob.PLAYER && key == "stream_ranking_rules" ->
            JsonPrimitive(schema["rankingRules"]!!.jsonObject["defaults"].toString())
        type == "boolean" -> JsonPrimitive(true)
        type == "int" || type == "long" -> JsonPrimitive(1)
        type == "float" || type == "double" -> JsonPrimitive(1.0)
        type == "string_set" -> JsonArray(listOf(JsonPrimitive("x")))
        else -> JsonPrimitive("x")
    }

    /** A blob with every key the TV syncs set to a value of its type. */
    private val everyKey: JsonObject = buildJsonObject {
        put("version", 1)
        put("features", JsonObject(features.mapValues { (feature, keys) ->
            JsonObject(keys.mapValues { (key, type) ->
                buildJsonObject {
                    put("type", type)
                    put("value", sample(feature, key, type))
                }
            })
        }))
    }

    @Test
    fun `the schema lists the features the desktop shares`() {
        listOf(
            SyncSettingsBlob.THEME,
            SyncSettingsBlob.LAYOUT,
            SyncSettingsBlob.PLAYER,
            SyncSettingsBlob.TMDB,
            SyncSettingsBlob.MDBLIST,
            SyncSettingsBlob.TRACKING,
            SyncSettingsBlob.STREAM_BADGES,
        ).forEach { assertTrue("$it is not a feature the TV syncs", it in features) }
    }

    // What a pull of a full TV blob writes back on the next push.
    @Test
    fun `everything the desktop writes back is a key the TV has, in the TV's type`() =
        assertMatchesTv(SyncSettingsBlob.withSharedSettings(null, SyncSettingsBlob.sharedSettings(everyKey)))

    // What a push of this computer's own settings writes: every shared setting the desktop has,
    // so a key the desktop reads under a name or type the TV doesn't use fails here, even though
    // a pull would only skip it.
    @Test
    fun `everything the desktop pushes from its own settings is a key the TV has, in the TV's type`() =
        assertMatchesTv(SyncSettingsBlob.withSharedSettings(null, DesktopSettings().toRemoteSharedSettings()))

    // A fresh install's first push can land on the TV and the website as if chosen (#1441), so the
    // desktop starts from the TV's defaults, apart from the few it overrides on purpose.
    @Test
    fun `a fresh desktop pushes the TV's default for every key with one`() {
        val defaults = schema["features"]!!.jsonObject.mapValues { (_, feature) -> feature.jsonObject["defaults"]!!.jsonObject }
        val written = SyncSettingsBlob.withSharedSettings(
            null,
            DesktopSettings(experience = ExperienceSettings.Fresh).toRemoteSharedSettings()
        )[SyncSettingsBlob.FEATURES]!!.jsonObject
        val compared = mutableSetOf<String>()
        val differences = written.flatMap { (feature, entries) ->
            entries.jsonObject.mapNotNull { (key, entry) ->
                val tvDefault = defaults[feature]?.get(key) ?: return@mapNotNull null
                val value = entry.jsonObject["value"] ?: return@mapNotNull null
                compared += "$feature.$key"
                if (sameValue(value, tvDefault) || "$feature.$key" in DESKTOP_OVERRIDES) null
                else "$feature.$key: desktop $value, TV $tvDefault"
            }
        }
        assertEquals(emptyList<String>(), differences)
        assertTrue("Compared too few keys (${compared.size}): is the schema missing its defaults?", compared.size >= 40)
        val stale = DESKTOP_OVERRIDES.keys - compared
        assertEquals("Overrides for keys that no longer differ or aren't pushed", emptySet<String>(), stale)
    }

    private fun sameValue(a: JsonElement, b: JsonElement): Boolean = when {
        a is JsonArray && b is JsonArray -> a.map { it.jsonPrimitive.content }.toSet() == b.map { it.jsonPrimitive.content }.toSet()
        a is JsonPrimitive && b is JsonPrimitive && !a.isString && !b.isString && a.doubleOrNull != null ->
            a.doubleOrNull == b.doubleOrNull
        else -> a == b
    }

    private fun assertMatchesTv(written: JsonObject) {
        val writtenFeatures = written[SyncSettingsBlob.FEATURES]!!.jsonObject
        assertTrue("The desktop wrote nothing", writtenFeatures.isNotEmpty())

        val problems = writtenFeatures.flatMap { (feature, entries) ->
            entries.jsonObject.mapNotNull { (key, entry) ->
                val type = entry.jsonObject["type"]?.jsonPrimitive?.contentOrNull
                val tvType = features[feature]?.get(key)
                when {
                    tvType == null && key in keptOnDevice[feature].orEmpty() -> null
                    tvType == null -> "$feature.$key: not a key the TV syncs"
                    type != tvType -> "$feature.$key: desktop writes $type, the TV stores $tvType"
                    else -> null
                }
            }
        }
        assertEquals(emptyList<String>(), problems)
    }

    private companion object {
        /** Keys whose desktop default differs from the TV's on purpose, and why. */
        val DESKTOP_OVERRIDES = mapOf(
            "layout_settings.modern_landscape_posters_enabled" to "the desktop keeps portrait posters",
        )
    }
}
