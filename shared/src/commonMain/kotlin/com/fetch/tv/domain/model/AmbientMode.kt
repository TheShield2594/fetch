package com.fetch.tv.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Ambient Mode's settings as a device keeps them for a profile, outside the Android TV's
 * DataStore (the Apple TV's profile folder): the same fields, the Android TV's defaults for what
 * a file leaves out or gets wrong.
 */
object AmbientModeCodec {
    @Serializable
    private data class Stored(
        val enabled: Boolean? = null,
        val timeoutMinutes: Int? = null,
        val catalogKeys: List<String>? = null,
        val face: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(settings: AmbientModeSettings): String = json.encodeToString(
        Stored.serializer(),
        Stored(settings.enabled, settings.timeoutMinutes, settings.catalogKeys, settings.face?.name),
    )

    /** [text] read back; the defaults for no file, a broken one, or a timeout the picker doesn't offer. */
    fun decode(text: String?): AmbientModeSettings {
        val stored = text?.let { runCatching { json.decodeFromString(Stored.serializer(), it) }.getOrNull() }
            ?: return AmbientModeSettings()
        val defaults = AmbientModeSettings()
        return AmbientModeSettings(
            enabled = stored.enabled ?: defaults.enabled,
            timeoutMinutes = stored.timeoutMinutes?.takeIf { it in AmbientModeSettings.TIMEOUT_OPTIONS_MINUTES }
                ?: defaults.timeoutMinutes,
            catalogKeys = stored.catalogKeys.orEmpty().distinct().take(AmbientModeSettings.MAX_CATALOGS),
            face = stored.face?.let { name -> AmbientFace.entries.firstOrNull { it.name == name } },
        )
    }
}

/**
 * Which titles Ambient Mode's slideshow shows, as the Android TV's `AmbientSlideLoader` picks
 * them: up to [AmbientModeSettings.MAX_CATALOGS] chosen catalogs (else the first one Home
 * shows), a shuffled sample of [ITEMS_PER_CATALOG] from each, taken in turn, each title once,
 * at most [MAX_SLIDES], and only titles with a backdrop.
 */
object AmbientSlides {
    const val ITEMS_PER_CATALOG = 30
    const val MAX_SLIDES = 60
    const val MAX_GENRES = 3

    /**
     * The catalogs to show, by key: the chosen ones that are still [available], in the order
     * chosen; with none, [homeFirst] (the first catalog Home shows), when there is one.
     */
    fun chosen(selected: List<String>, available: Set<String>, homeFirst: String?): List<String> =
        selected.filter { it in available }.distinct().take(AmbientModeSettings.MAX_CATALOGS)
            .ifEmpty { listOfNotNull(homeFirst) }

    /** One from each row in turn: the first of each, then the second of each, and so on. */
    fun <T> interleave(rows: List<List<T>>): List<T> {
        val longest = rows.maxOfOrNull { it.size } ?: 0
        return (0 until longest).flatMap { index -> rows.mapNotNull { it.getOrNull(index) } }
    }

    /**
     * The slides out of [rows] (each a catalog's titles, already sampled): taken in turn, each
     * [key] once, those [hasBackdrop], at most [MAX_SLIDES].
     */
    fun <T> pick(rows: List<List<T>>, key: (T) -> String, hasBackdrop: (T) -> Boolean): List<T> =
        interleave(rows).distinctBy(key).filter(hasBackdrop).take(MAX_SLIDES)
}
