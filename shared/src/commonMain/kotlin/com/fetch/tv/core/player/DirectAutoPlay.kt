package com.fetch.tv.core.player

import com.fetch.tv.core.streams.ranking.DeviceDecodeCapabilities
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.data.local.StreamAutoPlayMode
import com.fetch.tv.domain.model.Stream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import com.fetch.tv.core.sync.TvSyncDefaults

/**
 * How Play picks a source by itself, as a profile's synced `player_settings` carry the Android
 * TV's "Auto stream selection" (PlayerSettingsDataStore): the mode, its regex, the addons it may
 * pick from, how long it waits for slower addons, and whether a good enough best match starts
 * without waiting.
 */
data class StreamAutoPlaySettings(
    /** `stream_auto_play_mode`: the Android TV reads a missing or unknown value as Best match. */
    val mode: StreamAutoPlayMode = StreamAutoPlayMode.BEST_MATCH,
    /** `stream_auto_play_regex`, for Regex match. */
    val regex: String = TvSyncDefaults.PlayerSettings.STREAM_AUTO_PLAY_REGEX,
    /** `stream_auto_play_selected_addons`: the addons auto-play may pick from; empty for all. */
    val selectedAddons: Set<String> = TvSyncDefaults.PlayerSettings.STREAM_AUTO_PLAY_SELECTED_ADDONS,
    /** `stream_auto_play_timeout_seconds`: one of [TIMEOUT_VALUES]; [UNLIMITED] waits for every addon. */
    val timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
    /** `stream_auto_play_start_early`: Best match starts a good enough source without waiting. */
    val startEarly: Boolean = TvSyncDefaults.PlayerSettings.STREAM_AUTO_PLAY_START_EARLY,
) {
    /** A pattern Regex match can run (RE2, see [AutoPlayPattern]); false for a blank or broken one. */
    val regexUsable: Boolean get() = AutoPlayPattern.compile(regex) != null

    companion object {
        /** What the Android TV waits while no value is stored (`applyLegacyTimeoutSentinelMigration`). */
        const val DEFAULT_TIMEOUT_SECONDS = 3
        /** The Android TV's "Unlimited". */
        const val UNLIMITED = Int.MAX_VALUE
        /** The Android TV's slider stops (PlayerSettings.STREAM_AUTOPLAY_TIMEOUT_VALUES). */
        val TIMEOUT_VALUES: List<Int> = listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 15, 20, 25, 30, UNLIMITED)

        /**
         * A stored wait as the Android TV reads it: nothing is [DEFAULT_TIMEOUT_SECONDS], the old
         * Unlimited (11) is [UNLIMITED], one of [TIMEOUT_VALUES] stays, anything else goes to the
         * nearest bounded stop.
         */
        fun timeoutFromStored(stored: Int?): Int {
            val raw = stored ?: DEFAULT_TIMEOUT_SECONDS
            if (raw == 11) return UNLIMITED
            if (raw in TIMEOUT_VALUES) return raw
            return TIMEOUT_VALUES.filter { it != UNLIMITED }.minBy { kotlin.math.abs(it.toLong() - raw.toLong()) }
        }

        /** A wait with an end: neither Instant (0) nor [UNLIMITED]. */
        fun isBounded(timeoutSeconds: Int): Boolean = timeoutSeconds > 0 && timeoutSeconds != UNLIMITED
    }
}

object SyncedStreamAutoPlay {
    const val MODE_KEY = "stream_auto_play_mode"
    const val REGEX_KEY = "stream_auto_play_regex"
    const val SELECTED_ADDONS_KEY = "stream_auto_play_selected_addons"
    const val TIMEOUT_KEY = SyncedPlayerExtras.SOURCE_TIMEOUT_KEY
    const val START_EARLY_KEY = SyncedPlayerExtras.START_EARLY_KEY

    /** From a profile's synced settings (`{"features":{...}}`); the Android TV's defaults for what isn't there. */
    fun from(settings: JsonObject): StreamAutoPlaySettings {
        val player = (settings["features"] as? JsonObject)?.get(SyncedPlayerExtras.PLAYER_FEATURE) as? JsonObject
        fun value(key: String) = (player?.get(key) as? JsonObject)?.get("value")
        fun primitive(key: String) = value(key) as? JsonPrimitive
        val defaults = StreamAutoPlaySettings()
        return StreamAutoPlaySettings(
            mode = primitive(MODE_KEY)?.contentOrNull
                ?.let { name -> StreamAutoPlayMode.entries.firstOrNull { it.name == name } } ?: defaults.mode,
            regex = primitive(REGEX_KEY)?.contentOrNull ?: defaults.regex,
            selectedAddons = (value(SELECTED_ADDONS_KEY) as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet() ?: defaults.selectedAddons,
            timeoutSeconds = StreamAutoPlaySettings.timeoutFromStored(primitive(TIMEOUT_KEY)?.intOrNull),
            startEarly = primitive(START_EARLY_KEY)?.booleanOrNull ?: defaults.startEarly,
        )
    }

    /**
     * [settings] with [autoPlay] written as the Android TV stores it, each value with its type.
     * Only what differs from what [settings] already say is written, so a value never set stays
     * unset (and keeps following the Android TV's default); every other key is kept.
     */
    fun with(settings: JsonObject, autoPlay: StreamAutoPlaySettings): JsonObject {
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val player = features[SyncedPlayerExtras.PLAYER_FEATURE] as? JsonObject ?: JsonObject(emptyMap())
        val old = from(settings)
        val edits = buildMap {
            if (autoPlay.mode != old.mode) put(MODE_KEY, typed("string", JsonPrimitive(autoPlay.mode.name)))
            val regex = autoPlay.regex.trim()
            if (regex != old.regex) put(REGEX_KEY, typed("string", JsonPrimitive(regex)))
            if (autoPlay.selectedAddons != old.selectedAddons) {
                put(SELECTED_ADDONS_KEY, typed("string_set", JsonArray(autoPlay.selectedAddons.sorted().map(::JsonPrimitive))))
            }
            val timeout = StreamAutoPlaySettings.timeoutFromStored(autoPlay.timeoutSeconds)
            if (timeout != old.timeoutSeconds) put(TIMEOUT_KEY, typed("int", JsonPrimitive(timeout)))
            if (autoPlay.startEarly != old.startEarly) put(START_EARLY_KEY, typed("boolean", JsonPrimitive(autoPlay.startEarly)))
        }
        if (edits.isEmpty()) return settings
        return JsonObject(settings + ("features" to JsonObject(features + (SyncedPlayerExtras.PLAYER_FEATURE to JsonObject(player + edits)))))
    }

    private fun typed(type: String, value: kotlinx.serialization.json.JsonElement) = buildJsonObject {
        put("type", type)
        put("value", value)
    }
}

/**
 * Play's own pick, as the Android TV's sources screen makes it when "Auto stream selection" isn't
 * Manual (StreamScreenViewModel's direct auto-play flow): "Finding stream source" while the addons
 * answer, then the chosen source plays, or the sources list shows when nothing fits.
 *
 * It picks once it's ready: every addon has answered, or the addons auto-play is limited to have
 * ([StreamAutoPlaySelection.sourcesNeededForPick]), or (Best match with "Start without waiting")
 * the best so far is good enough, or the wait is up. A source from the show's remembered binge
 * group plays as soon as it shows up. Instant and Unlimited start picking from the first answer;
 * Unlimited then keeps waiting for a fitting one until every addon has answered or
 * [HARD_TIMEOUT_MS] passes, as on the Android TV.
 */
class DirectAutoPlay(private val selection: StreamAutoPlaySelection) {
    sealed interface Decision {
        /** Play [stream]; [sameGroup] when the show's remembered release decided it. */
        data class Play(val stream: Stream, val sameGroup: Boolean) : Decision
        /** Keep waiting for addons. */
        data object Wait : Decision
        /** Nothing fits: show the sources list. */
        data object ShowList : Decision
    }

    /**
     * Whether Play picks by itself at all: a mode other than Manual (a Regex match with a pattern
     * that runs), or a remembered binge group for the show ([hasRememberedGroup]), which plays
     * even in Manual mode. "Reuse last link" is decided before this.
     */
    fun isActive(settings: StreamAutoPlaySettings, hasRememberedGroup: Boolean): Boolean = when {
        settings.mode == StreamAutoPlayMode.REGEX_MATCH && !settings.regexUsable -> false
        settings.mode != StreamAutoPlayMode.MANUAL -> true
        else -> hasRememberedGroup
    }

    /**
     * The decision for the answers so far. [streams] are every answer's sources in the installed
     * addons' order (media servers first); [rememberedGroupMatch] the source in the show's
     * remembered binge group, when one showed up ([NextSourceRules.rememberedGroup]);
     * [answeredNames] the sources that have answered and [neededNames] the ones the pick needs
     * ([StreamAutoPlaySelection.sourcesNeededForPick]); [allAnswered] once every one has;
     * [elapsedMs] since Play was pressed.
     */
    fun decide(
        streams: List<Stream>,
        settings: StreamAutoPlaySettings,
        installedAddonNames: Set<String>,
        rememberedGroupMatch: Stream?,
        answeredNames: Set<String>,
        neededNames: Set<String>?,
        allAnswered: Boolean,
        elapsedMs: Long,
        rankingRules: StreamRankingRules = StreamRankingRules(),
        device: DeviceDecodeCapabilities = DeviceDecodeCapabilities.current,
    ): Decision {
        if (rememberedGroupMatch != null) return Decision.Play(rememberedGroupMatch, sameGroup = true)
        val unlimited = settings.timeoutSeconds == StreamAutoPlaySettings.UNLIMITED
        val timeoutElapsed = !StreamAutoPlaySettings.isBounded(settings.timeoutSeconds) ||
            elapsedMs >= settings.timeoutSeconds * 1_000L
        val hardTimeout = elapsedMs >= HARD_TIMEOUT_MS

        fun pick(): Stream? = selection.selectAutoPlayStream(
            streams = streams,
            mode = settings.mode,
            regexPattern = settings.regex,
            installedAddonNames = installedAddonNames,
            selectedAddons = settings.selectedAddons,
            rankingRules = rankingRules,
            device = device,
        )

        val goodEnoughEarly = settings.mode == StreamAutoPlayMode.BEST_MATCH && settings.startEarly &&
            pick()?.let { selection.isGoodEnoughToStartEarly(it, rankingRules) } == true
        val neededAnswered = neededNames?.all { it in answeredNames } == true
        val ready = allAnswered || neededAnswered || goodEnoughEarly || timeoutElapsed
        if (ready) pick()?.let { return Decision.Play(it, sameGroup = false) }
        return when {
            allAnswered || hardTimeout -> Decision.ShowList
            // A bounded wait (or Instant) that ran out with answers in and nothing fitting shows
            // the list; Unlimited keeps waiting for one that fits.
            timeoutElapsed && !unlimited && answeredNames.isNotEmpty() -> Decision.ShowList
            else -> Decision.Wait
        }
    }

    companion object {
        /** However the wait is set, the list shows after this long without a pick (the Android TV's hard timeout). */
        const val HARD_TIMEOUT_MS = 60_000L
    }
}
