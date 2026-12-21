package com.fetch.tv.core.player

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs

/**
 * How the player's controls behave and which audio it starts with, as a profile's synced
 * `player_settings` carry the Android TV's (PlayerSettingsDataStore): how far Left and Right skip,
 * how long the controls and the seek bubble stay up, and the preferred and secondary audio
 * languages ([AudioLanguagePreference]).
 */
data class PlayerControlSettings(
    /** `seek_back_seconds`: one of [SEEK_BACK_VALUES]. */
    val seekBackSeconds: Int = DEFAULT_SEEK_BACK_SECONDS,
    /** `seek_forward_seconds`: one of [SEEK_FORWARD_VALUES]. */
    val seekForwardSeconds: Int = DEFAULT_SEEK_FORWARD_SECONDS,
    /** `controls_auto_hide_seconds`: how long the controls stay up with no input while playing. */
    val controlsAutoHideSeconds: Int = DEFAULT_CONTROLS_AUTO_HIDE_SECONDS,
    /** `seek_feedback_linger_ms`: how long the seek bubble stays up after a seek lands. */
    val seekFeedbackLingerMs: Int = DEFAULT_SEEK_FEEDBACK_LINGER_MS,
    /** `preferred_audio_language`: "device", "default", "original" or a language code. */
    val preferredAudioLanguage: String = AudioLanguagePreference.PREFERRED_DEFAULT,
    /** `secondary_preferred_audio_language`: a language code, or none. */
    val secondaryAudioLanguage: String? = null,
) {
    companion object {
        const val DEFAULT_SEEK_BACK_SECONDS = 10
        const val DEFAULT_SEEK_FORWARD_SECONDS = 30
        const val DEFAULT_CONTROLS_AUTO_HIDE_SECONDS = 4
        const val DEFAULT_SEEK_FEEDBACK_LINGER_MS = 1_500
        /** The Android TV's choices; a stored value goes to the nearest. */
        val SEEK_BACK_VALUES: List<Int> = listOf(5, 10, 15, 20, 30, 45, 60)
        val SEEK_FORWARD_VALUES: List<Int> = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120)
        val CONTROLS_AUTO_HIDE_VALUES: List<Int> = listOf(2, 3, 4, 5, 6, 8, 10, 15, 20, 30)
        val SEEK_FEEDBACK_LINGER_VALUES: List<Int> = listOf(500, 1_000, 1_500, 2_000, 3_000, 5_000)

        /** [stored] as one of [values]: the nearest, or [default] when nothing is stored. */
        fun nearest(stored: Long?, values: List<Int>, default: Int): Int =
            stored?.let { value -> values.minBy { abs(it - value) } } ?: default
    }
}

object SyncedPlayerControls {
    const val SEEK_BACK_KEY = "seek_back_seconds"
    const val SEEK_FORWARD_KEY = "seek_forward_seconds"
    const val CONTROLS_AUTO_HIDE_KEY = "controls_auto_hide_seconds"
    const val SEEK_FEEDBACK_LINGER_KEY = "seek_feedback_linger_ms"
    const val PREFERRED_AUDIO_KEY = "preferred_audio_language"
    const val SECONDARY_AUDIO_KEY = "secondary_preferred_audio_language"

    /** From a profile's synced settings (`{"features":{...}}`); the Android TV's defaults for what isn't there. */
    fun from(settings: JsonObject): PlayerControlSettings {
        val player = (settings["features"] as? JsonObject)?.get(SyncedPlayerExtras.PLAYER_FEATURE) as? JsonObject
        fun primitive(key: String): JsonPrimitive? = (player?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive
        fun number(key: String): Long? = primitive(key)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
        val d = PlayerControlSettings()
        return PlayerControlSettings(
            seekBackSeconds = PlayerControlSettings.nearest(number(SEEK_BACK_KEY), PlayerControlSettings.SEEK_BACK_VALUES, d.seekBackSeconds),
            seekForwardSeconds = PlayerControlSettings.nearest(number(SEEK_FORWARD_KEY), PlayerControlSettings.SEEK_FORWARD_VALUES, d.seekForwardSeconds),
            controlsAutoHideSeconds = PlayerControlSettings.nearest(
                number(CONTROLS_AUTO_HIDE_KEY), PlayerControlSettings.CONTROLS_AUTO_HIDE_VALUES, d.controlsAutoHideSeconds
            ),
            seekFeedbackLingerMs = PlayerControlSettings.nearest(
                number(SEEK_FEEDBACK_LINGER_KEY), PlayerControlSettings.SEEK_FEEDBACK_LINGER_VALUES, d.seekFeedbackLingerMs
            ),
            preferredAudioLanguage = primitive(PREFERRED_AUDIO_KEY)?.contentOrNull
                ?.let(AudioLanguagePreference::normalizeStored)?.takeIf { it.isNotBlank() } ?: d.preferredAudioLanguage,
            secondaryAudioLanguage = AudioLanguagePreference.normalizeSecondary(primitive(SECONDARY_AUDIO_KEY)?.contentOrNull),
        )
    }

    /**
     * [settings] with [controls] written as the Android TV stores them, each value with its type.
     * Only what differs from what [settings] already say is written, so a value never set keeps
     * following the Android TV's default. No secondary language removes the key, as the Android
     * TV does. Every other key is kept.
     */
    fun with(settings: JsonObject, controls: PlayerControlSettings): JsonObject {
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val player = features[SyncedPlayerExtras.PLAYER_FEATURE] as? JsonObject ?: JsonObject(emptyMap())
        val old = from(settings)
        fun number(value: Int) = typed("int", JsonPrimitive(value))
        val edited = player.toMutableMap()
        if (controls.seekBackSeconds != old.seekBackSeconds) {
            edited[SEEK_BACK_KEY] = number(PlayerControlSettings.nearest(controls.seekBackSeconds.toLong(), PlayerControlSettings.SEEK_BACK_VALUES, 0))
        }
        if (controls.seekForwardSeconds != old.seekForwardSeconds) {
            edited[SEEK_FORWARD_KEY] = number(PlayerControlSettings.nearest(controls.seekForwardSeconds.toLong(), PlayerControlSettings.SEEK_FORWARD_VALUES, 0))
        }
        if (controls.controlsAutoHideSeconds != old.controlsAutoHideSeconds) {
            edited[CONTROLS_AUTO_HIDE_KEY] = number(
                PlayerControlSettings.nearest(controls.controlsAutoHideSeconds.toLong(), PlayerControlSettings.CONTROLS_AUTO_HIDE_VALUES, 0)
            )
        }
        if (controls.seekFeedbackLingerMs != old.seekFeedbackLingerMs) {
            edited[SEEK_FEEDBACK_LINGER_KEY] = number(
                PlayerControlSettings.nearest(controls.seekFeedbackLingerMs.toLong(), PlayerControlSettings.SEEK_FEEDBACK_LINGER_VALUES, 0)
            )
        }
        val preferred = AudioLanguagePreference.normalizeStored(controls.preferredAudioLanguage).ifBlank { AudioLanguagePreference.DEVICE }
        if (preferred != old.preferredAudioLanguage) edited[PREFERRED_AUDIO_KEY] = typed("string", JsonPrimitive(preferred))
        val secondary = AudioLanguagePreference.normalizeSecondary(controls.secondaryAudioLanguage)
        if (secondary != old.secondaryAudioLanguage) {
            if (secondary == null) edited.remove(SECONDARY_AUDIO_KEY) else edited[SECONDARY_AUDIO_KEY] = typed("string", JsonPrimitive(secondary))
        }
        if (edited == player) return settings
        return JsonObject(settings + ("features" to JsonObject(features + (SyncedPlayerExtras.PLAYER_FEATURE to JsonObject(edited)))))
    }

    private fun typed(type: String, value: JsonElement) = buildJsonObject {
        put("type", type)
        put("value", value)
    }
}
