package com.fetch.tv.core.sync

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.fetch.tv.TestPreferencesStore
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.data.local.PlayerSettingsDataStore
import com.fetch.tv.data.local.ProfileDataStoreFactory
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The schema's defaults (#1441) are read out of the TV's code by [SyncedSettingsSchemaTest]'s
 * scanner. This checks the player's, the largest feature, against the store itself: storing a
 * key's schema default must read exactly like storing nothing.
 */
class SyncedSettingsDefaultsTest {

    @Test
    fun `every player_settings default in the schema reads like an absent key`() = runBlocking {
        val feature = schema()["features"]!!.jsonObject["player_settings"]!!.jsonObject
        val types = feature["keys"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        val defaults = feature["defaults"]!!.jsonObject
        assertTrue("The schema lists no player_settings defaults", defaults.isNotEmpty())

        val absent = read(base())
        val wrong = defaults.filter { (key, value) ->
            read(base().apply { put(key, types.getValue(key), value) }) != absent
        }.keys
        assertTrue("These schema defaults are not what PlayerSettingsDataStore reads an absent key as: $wrong", wrong.isEmpty())
    }

    private fun base(): MutablePreferences = mutablePreferencesOf(
        // A set language, so reading needs no device locale (absent in JVM tests).
        stringPreferencesKey("subtitle_preferred_language") to "en",
        // Unset, this follows whether any subtitle style key is stored; set, those keys read alone.
        booleanPreferencesKey("subtitle_use_system_caption_style") to false,
        // A store holding anything is an old profile, which gets the pre-#408 binge values for
        // keys it never set; the defaults are those of a new profile.
        booleanPreferencesKey("migration_binge_defaults_done") to true,
    )

    private suspend fun read(prefs: MutablePreferences): Any {
        val factory = mockk<ProfileDataStoreFactory> { every { get(any(), any()) } returns TestPreferencesStore(prefs) }
        val profileManager = mockk<ProfileManager> { every { activeProfileId } returns MutableStateFlow(1) }
        val store = PlayerSettingsDataStore(factory, profileManager, mockk<Context>(relaxed = true))
        return withTimeout(10_000) { store.playerSettingsFor(1).first() }
    }

    private fun MutablePreferences.put(key: String, type: String, value: JsonElement) {
        when (type) {
            "boolean" -> this[booleanPreferencesKey(key)] = value.jsonPrimitive.boolean
            "int" -> this[intPreferencesKey(key)] = value.jsonPrimitive.long.toInt()
            "long" -> this[longPreferencesKey(key)] = value.jsonPrimitive.long
            "float" -> this[floatPreferencesKey(key)] = value.jsonPrimitive.double.toFloat()
            "double" -> this[doublePreferencesKey(key)] = value.jsonPrimitive.double
            "string" -> this[stringPreferencesKey(key)] = value.jsonPrimitive.content
            "string_set" -> this[stringSetPreferencesKey(key)] = (value as JsonArray).map { it.jsonPrimitive.content }.toSet()
            else -> error("Unknown type $type for $key")
        }
    }

    private fun schema(): JsonObject {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        val text = File(dir!!, "web/packages/shared/src/tv-sync-schema.ts").readText()
        val json = text.substringAfter("TV_SYNC_SCHEMA: TvSyncSchema = ").substringBeforeLast(";")
        return Json.parseToJsonElement(json).jsonObject
    }
}
