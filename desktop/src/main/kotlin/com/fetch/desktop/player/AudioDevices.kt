package com.fetch.desktop.player

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/** One of mpv's audio outputs: its `audio-device` value and what to call it. */
data class AudioDevice(val name: String, val description: String)

/** The built-in player's audio output picker (#763), from mpv's `audio-device-list`. */
object AudioDevices {
    private val json = Json { ignoreUnknownKeys = true }

    /** `[{"name":"pulse/…","description":"…"}]` as devices, "auto" first; empty when unreadable. */
    fun parse(raw: String?): List<AudioDevice> {
        if (raw.isNullOrBlank()) return emptyList()
        val devices = runCatching {
            json.parseToJsonElement(raw).jsonArray.mapNotNull { element ->
                val o = element as? JsonObject ?: return@mapNotNull null
                val name = o["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                AudioDevice(name, o["description"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: name)
            }
        }.getOrDefault(emptyList()).distinctBy { it.name }
        return devices.sortedBy { if (it.name == "auto") 0 else 1 }
    }
}
