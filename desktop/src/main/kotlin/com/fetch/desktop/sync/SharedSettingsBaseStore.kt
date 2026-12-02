package com.fetch.desktop.sync

import com.fetch.desktop.data.PrivateFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * A profile's `synced-settings.json`: the shared settings as the last sync with one website
 * profile left them ([SyncSettingsBlob.sharedSlice]), so a push can tell a setting changed here
 * from a stale copy of one changed on the website or a TV ([SyncSettingsBlob.mergeSharedSettings]).
 * Scoped like [ProviderKeyBaseStore]: another website, or another account's profile, starts over
 * as a first sync.
 */
class SharedSettingsBaseStore(private val file: File) {
    @Serializable
    private data class Saved(val scope: String = "", val base: JsonObject? = null)

    private val json = Json { ignoreUnknownKeys = true }

    /** The settings last synced within [scope], or null when there are none. */
    fun load(scope: String): JsonObject? {
        if (!file.exists()) return null
        val saved = runCatching { json.decodeFromString(Saved.serializer(), file.readText()) }.getOrNull() ?: return null
        return saved.base.takeIf { saved.scope == scope }
    }

    fun save(scope: String, base: JsonObject) {
        PrivateFiles.writeText(file, json.encodeToString(Saved.serializer(), Saved(scope, base)))
    }
}
