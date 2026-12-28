package com.fetch.tv.data.youtube

import com.fetch.tv.core.sync.TvSyncDefaults
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Why a trailer can't be played: the Android TV's YouTubeExtractionFailure, worded for the screen. */
enum class TrailerFailure(val message: String) {
    AGE_RESTRICTED("This trailer is age-restricted on YouTube."),
    SIGN_IN_REQUIRED("YouTube only plays this trailer when signed in."),
    REGION_BLOCKED("This trailer isn't available in your country."),
    LIVE_NOT_STARTED("This video hasn't started yet."),
    UNAVAILABLE("This trailer is no longer on YouTube."),
    RATE_LIMITED("YouTube is refusing requests for a while. Try again in a few minutes."),
    NO_PLAYABLE_STREAM("YouTube has no version of this trailer that plays here."),
    FAILED("Couldn't reach YouTube."),
}

/** A trailer to play, or why not. */
sealed interface TrailerResult {
    /** [url] plays in Apple's player: an HLS manifest when [isHls], else one progressive MP4. */
    data class Playable(val url: String, val isHls: Boolean) : TrailerResult

    data class Failed(val reason: TrailerFailure) : TrailerResult
}

/**
 * A YouTube trailer as Apple's player takes it: YouTube's own Apple clients (visionOS, then iOS)
 * answer with an HLS manifest, which AVPlayer plays as it is, audio and video together and at
 * the quality the line allows. No JavaScript player, no signatures to unscramble, as on the
 * Android TV (#953): what those clients don't give can't be played.
 *
 * The Android TV's InAppYouTubeExtractor does the same for ExoPlayer, which needs separate video
 * and audio streams; its visitor id, rate-limit pause and failure reasons are kept here.
 * Requests are anonymous: no account, no cookies.
 */
class YouTubeTrailers(
    private val http: HttpTransport,
    private val now: () -> Long,
) {
    private class Client(val key: String, val id: String, val version: String, val userAgent: String, val context: Map<String, String>)

    private class Config(val visitorData: String?, val fetchedAt: Long, val ttlMs: Long)

    private class RateLimited : Exception()

    private val configLock = Mutex()
    private var config: Config? = null

    /** The id that ended in a pause: never used again, whichever config holds it. */
    private var refusedId: String? = null
    private var strikes = 0
    private var blockedUntil = 0L

    /**
     * Plays [ytId], or says why it can't, as YouTube answers a device in [language] and [country]
     * ("en", "US"). Never throws but for cancellation.
     */
    suspend fun resolve(ytId: String, language: String, country: String): TrailerResult {
        if (!isVideoId(ytId)) return TrailerResult.Failed(TrailerFailure.UNAVAILABLE)
        if (now() < blockedUntil) return TrailerResult.Failed(TrailerFailure.RATE_LIMITED)
        val locale = language to country
        // A pause set while this call was out (another call's 429) outlives this call's success.
        val strikesWhenAdmitted = strikes
        return try {
            val result = withTimeout(TIMEOUT_MS) {
                var config = config()
                var refreshes = 0
                var lastTry = false
                var result = attempt(ytId, locale, config, lastTry)
                // A new visitor id fixes a bot check, and a sign-in refusal from every client.
                while (!lastTry && (result is Attempt.BotRefused || (result is Attempt.Stale && refreshes == 0))) {
                    val refused = config
                    config = config(replacing = refused)
                    refreshes++
                    // Without a different id another try would end the same way.
                    lastTry = refreshes == YouTubeVisitorId.MAX_REFRESHES ||
                        config.visitorData == null || config.visitorData == refused.visitorData
                    result = attempt(ytId, locale, config, lastTry)
                }
                result
            }
            when (result) {
                is Attempt.Done -> {
                    if (result.result is TrailerResult.Playable && strikes == strikesWhenAdmitted) {
                        strikes = 0
                        blockedUntil = 0L
                    }
                    result.result
                }
                Attempt.Stale -> TrailerResult.Failed(TrailerFailure.SIGN_IN_REQUIRED)
                Attempt.BotRefused -> throw RateLimited()
            }
        } catch (e: TimeoutCancellationException) {
            TrailerResult.Failed(TrailerFailure.FAILED)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RateLimited) {
            strikes++
            blockedUntil = now() + (BASE_COOLDOWN_MS shl (strikes - 1).coerceAtMost(MAX_DOUBLINGS)).coerceAtMost(MAX_COOLDOWN_MS)
            TrailerResult.Failed(TrailerFailure.RATE_LIMITED)
        } catch (e: Exception) {
            TrailerResult.Failed(TrailerFailure.FAILED)
        }
    }

    private sealed interface Attempt {
        data class Done(val result: TrailerResult) : Attempt
        /** Every client asked to sign in. */
        data object Stale : Attempt
        /** YouTube took this visitor id for a bot. */
        data object BotRefused : Attempt
    }

    private suspend fun attempt(ytId: String, locale: Pair<String, String>, config: Config, lastTry: Boolean): Attempt {
        val refusals = mutableListOf<TrailerFailure>()
        var loginRequired = 0
        var progressive: String? = null
        var ciphered = 0
        // A client that fails (an error status, a broken answer) leaves the other client to try, and
        // so does a bot check on the last try. Before that a bot check stops here: the id is
        // refused by the other client too, so a new one comes first. A 429 stops at once.
        var failedRequest: Exception? = null
        var botRefused = false
        for (client in CLIENTS) {
            val response = try {
                player(config, ytId, client, locale)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RateLimited) {
                throw e
            } catch (e: Exception) {
                failedRequest = e
                continue
            }
            val failure = failureFor(response, locale.second)
            if (failure != null) {
                if (failure == TrailerFailure.RATE_LIMITED) {
                    if (!lastTry && progressive == null) return Attempt.BotRefused
                    botRefused = true
                    continue
                }
                if (statusOf(response) == "LOGIN_REQUIRED") loginRequired++
                refusals += failure
                continue
            }
            val streaming = response["streamingData"] as? JsonObject ?: continue
            streaming.string("hlsManifestUrl")?.takeIf { it.isNotBlank() }?.let {
                return Attempt.Done(TrailerResult.Playable(it, isHls = true))
            }
            val formats = (streaming["formats"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            ciphered += formats.count { it.string("url") == null && (it.string("signatureCipher") != null || it.string("cipher") != null) }
            // A muxed MP4 with a plain link, should no client give HLS: the tallest one.
            if (progressive == null) {
                progressive = formats
                    .filter { it.string("mimeType")?.startsWith("video/mp4") == true }
                    .mapNotNull { f -> f.string("url")?.takeUnless(::hasNParameter)?.let { it to (f.number("height") ?: 0.0) } }
                    .maxByOrNull { it.second }?.first
            }
        }
        progressive?.let { return Attempt.Done(TrailerResult.Playable(it, isHls = false)) }
        if (botRefused) {
            // The next play asks for a new id rather than start from this one. Noted without the
            // lock, which another play can hold for a whole request.
            refusedId = config.visitorData
            return Attempt.BotRefused
        }
        if (loginRequired == CLIENTS.size) return Attempt.Stale
        // Nothing but failed requests: the network's fault, not the video's.
        if (refusals.isEmpty() && ciphered == 0) failedRequest?.let { throw it }
        val reason = mostSpecific(if (ciphered > 0) refusals + TrailerFailure.NO_PLAYABLE_STREAM else refusals)
            ?: TrailerFailure.NO_PLAYABLE_STREAM
        return Attempt.Done(TrailerResult.Failed(reason))
    }

    /**
     * The visitor id to ask with, cached. [replacing] is a config YouTube refused: a new id is asked
     * for, unless another play already did.
     */
    private suspend fun config(replacing: Config? = null): Config = configLock.withLock {
        val cached = config
        val refused = cached != null && (
            (replacing != null && cached.visitorData == replacing.visitorData) ||
                (cached.visitorData != null && cached.visitorData == refusedId)
            )
        if (cached != null && !refused && now() - cached.fetchedAt < cached.ttlMs) return@withLock cached
        val id = try {
            http.execute(
                HttpRequest("POST", YouTubeVisitorId.URL, YouTubeVisitorId.headers, YouTubeVisitorId.body, "application/json"),
            ).takeIf { it.isSuccessful }?.let { YouTubeVisitorId.parse(it.body) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val fresh = if (id != null) {
            Config(id, now(), CONFIG_TTL_MS)
        } else {
            // The player API may still answer, even without an id. Briefly, then ask again.
            Config(cached?.visitorData?.takeIf { it != refusedId }, now(), FALLBACK_CONFIG_TTL_MS)
        }
        config = fresh
        fresh
    }

    private suspend fun player(config: Config, ytId: String, client: Client, locale: Pair<String, String>): JsonObject {
        val (hl, gl) = locale
        val body = buildJsonObject {
            put("videoId", ytId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("context") {
                putJsonObject("client") {
                    client.context.forEach { (k, v) -> put(k, v) }
                    put("hl", hl)
                    put("gl", gl)
                }
            }
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") { put("html5Preference", "HTML5_PREF_WANTS") }
            }
        }
        val headers = buildMap {
            put("accept-language", "$hl-$gl,$hl;q=0.9")
            put("origin", "https://www.youtube.com")
            put("x-youtube-client-name", client.id)
            put("x-youtube-client-version", client.version)
            put("user-agent", client.userAgent)
            config.visitorData?.takeIf { it.isNotBlank() }?.let { put("x-goog-visitor-id", it) }
        }
        val response = http.execute(
            HttpRequest("POST", "${YouTubeInnerTube.INNERTUBE_URL}/player?key=$API_KEY", headers, body.toString(), "application/json"),
        )
        if (response.code == HTTP_TOO_MANY_REQUESTS) throw RateLimited()
        if (!response.isSuccessful) error("player ${client.key} answered ${response.code}")
        return json.parseToJsonElement(response.body).jsonObject
    }

    companion object {
        /** YouTube's published InnerTube key. */
        internal const val API_KEY = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"
        private const val WEB_USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
        private const val TIMEOUT_MS = 30_000L
        private const val CONFIG_TTL_MS = 3 * 60 * 60 * 1000L
        private const val FALLBACK_CONFIG_TTL_MS = 10 * 60 * 1000L
        private const val HTTP_TOO_MANY_REQUESTS = 429
        internal const val BASE_COOLDOWN_MS = 60_000L
        private const val MAX_COOLDOWN_MS = 15 * 60_000L
        private const val MAX_DOUBLINGS = 4

        private val json = Json { ignoreUnknownKeys = true }

        // The Android TV's clients that answer with HLS, in its order (InAppYouTubeExtractor).
        private val CLIENTS = listOf(
            Client(
                key = "visionos", id = "101", version = "1.02",
                userAgent = WEB_USER_AGENT,
                context = mapOf(
                    "clientName" to "VISIONOS", "clientVersion" to "1.02", "deviceMake" to "Apple",
                    "deviceModel" to "RealityDevice17,1", "osName" to "visionOS", "osVersion" to "26.5.23O471",
                ),
            ),
            Client(
                key = "ios", id = "5", version = "20.10.1",
                userAgent = "com.google.ios.youtube/20.10.1 (iPhone16,2; U; CPU iOS 17_4 like Mac OS X)",
                context = mapOf(
                    "clientName" to "IOS", "clientVersion" to "20.10.1", "deviceModel" to "iPhone16,2",
                    "osName" to "iPhone", "osVersion" to "17.4.0.21E219", "platform" to "MOBILE",
                ),
            ),
        )

        /** An 11-character YouTube video id. */
        fun isVideoId(id: String): Boolean =
            id.length == 11 && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

        private fun statusOf(response: JsonObject): String? = (response["playabilityStatus"] as? JsonObject)?.string("status")

        /**
         * Why a player response refuses the video; null when it plays. The status and the
         * structured hints first; the reason text, which follows the device language, only as
         * a fallback, as on the Android TV (failureForPlayability).
         */
        internal fun failureFor(response: JsonObject, country: String): TrailerFailure? {
            val playability = response["playabilityStatus"] as? JsonObject
            val status = playability?.string("status")
            val words = playability?.string("reason").orEmpty().lowercase()
                .map { if (it.isLetter()) it else ' ' }.joinToString("")
                .split(' ').filter { it.isNotEmpty() }.toSet()
            val ageGated = (playability?.number("desktopLegacyAgeGateReason") ?: 0.0) > 0.0 ||
                (playability?.get("errorScreen") as? JsonObject)?.containsKey("playerAgeGateRenderer") == true
            val countries = ((response["microformat"] as? JsonObject)?.get("playerMicroformatRenderer") as? JsonObject)
                ?.get("availableCountries") as? JsonArray
            val notInCountry = !countries.isNullOrEmpty() &&
                countries.none { (it as? JsonPrimitive)?.contentOrNull.equals(country, ignoreCase = true) }
            return when {
                status == null || status == "OK" -> null
                status == "LIVE_STREAM_OFFLINE" -> TrailerFailure.LIVE_NOT_STARTED
                status == "AGE_CHECK_REQUIRED" || status == "AGE_VERIFICATION_REQUIRED" || ageGated -> TrailerFailure.AGE_RESTRICTED
                notInCountry -> TrailerFailure.REGION_BLOCKED
                status == "LOGIN_REQUIRED" -> when {
                    "bot" in words -> TrailerFailure.RATE_LIMITED
                    "age" in words -> TrailerFailure.AGE_RESTRICTED
                    else -> TrailerFailure.SIGN_IN_REQUIRED
                }
                "age" in words -> TrailerFailure.AGE_RESTRICTED
                "country" in words || "region" in words -> TrailerFailure.REGION_BLOCKED
                "members" in words || "private" in words -> TrailerFailure.SIGN_IN_REQUIRED
                else -> TrailerFailure.UNAVAILABLE
            }
        }

        /** The most telling reason any client gave: a property of the video beats "unavailable". */
        internal fun mostSpecific(failures: Collection<TrailerFailure>): TrailerFailure? = listOf(
            TrailerFailure.AGE_RESTRICTED, TrailerFailure.REGION_BLOCKED, TrailerFailure.SIGN_IN_REQUIRED,
            TrailerFailure.LIVE_NOT_STARTED, TrailerFailure.NO_PLAYABLE_STREAM, TrailerFailure.UNAVAILABLE,
        ).firstOrNull { it in failures }

        /** A googlevideo link with an `n` parameter: the CDN refuses it until YouTube's player transforms it. */
        private fun hasNParameter(url: String): Boolean = url.contains("&n=") || url.contains("?n=")

        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
    }
}

/** The detail page's Trailer button, as the profile's synced layout settings have it (on unless turned off). */
object SyncedTrailerButton {
    const val FEATURE = "layout_settings"
    const val KEY = "detail_page_trailer_button_enabled"

    fun enabled(settings: JsonObject): Boolean {
        val layout = (settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject
        val value = (layout?.get(KEY) as? JsonObject)?.get("value") as? JsonPrimitive
        return value?.booleanOrNull ?: true
    }
}

/**
 * Home's focused-card trailer, as the profile's synced layout settings have it and the Android
 * TV's `LayoutPreferenceDataStore` reads them: off unless turned on, muted unless turned up, and
 * playing either behind the hero (`HERO_MEDIA`, [enabled]) or in the focused card, grown to show
 * it (`EXPANDED_CARD`, [inCard]). Never both.
 */
data class HeroTrailer(val enabled: Boolean = false, val muted: Boolean = true, val inCard: Boolean = false)

object SyncedHeroTrailer {
    const val FEATURE = "layout_settings"
    const val ENABLED_KEY = "focused_poster_backdrop_trailer_enabled"
    const val MUTED_KEY = "focused_poster_backdrop_trailer_muted"
    const val TARGET_KEY = "focused_poster_backdrop_trailer_playback_target"
    const val HERO_TARGET = "HERO_MEDIA"
    const val CARD_TARGET = "EXPANDED_CARD"

    fun of(settings: JsonObject): HeroTrailer {
        val layout = (settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject
        fun value(key: String) = (layout?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive
        // An unknown target reads as the hero, as the Android TV reads it.
        val target = value(TARGET_KEY)?.contentOrNull?.takeIf { it == CARD_TARGET } ?: HERO_TARGET
        val on = value(ENABLED_KEY)?.booleanOrNull ?: false
        return HeroTrailer(
            enabled = on && target == HERO_TARGET,
            muted = value(MUTED_KEY)?.booleanOrNull ?: true,
            inCard = on && target == CARD_TARGET,
        )
    }
}

/**
 * A title page's trailer autoplay, as the profile's synced `trailer_settings` have it and the
 * Android TV's `TrailerSettingsDataStore` reads them: on unless turned off, after [delaySeconds]
 * of the Play button keeping focus; [playInBackground] plays it behind the page instead of in
 * place of it; [pauseOnScroll] pauses one playing behind the page once it's scrolled down.
 */
data class TrailerAutoplay(
    val enabled: Boolean = TvSyncDefaults.TrailerSettings.TRAILER_ENABLED,
    val delaySeconds: Int = TvSyncDefaults.TrailerSettings.TRAILER_DELAY_SECONDS,
    val playInBackground: Boolean = TvSyncDefaults.TrailerSettings.TRAILER_PLAY_IN_BACKGROUND,
    val pauseOnScroll: Boolean = TvSyncDefaults.TrailerSettings.TRAILER_PAUSE_ON_SCROLL,
)

object SyncedTrailerAutoplay {
    const val FEATURE = "trailer_settings"

    /** From a profile's synced settings (`{"features":{...}}`); the defaults for what isn't there. */
    fun of(settings: JsonObject): TrailerAutoplay {
        val feature = (settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject
        fun value(key: String) = (feature?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive
        val defaults = TrailerAutoplay()
        return TrailerAutoplay(
            enabled = value("trailer_enabled")?.booleanOrNull ?: defaults.enabled,
            delaySeconds = value("trailer_delay_seconds")?.intOrNull?.coerceAtLeast(0) ?: defaults.delaySeconds,
            playInBackground = value("trailer_play_in_background")?.booleanOrNull ?: defaults.playInBackground,
            pauseOnScroll = value("trailer_pause_on_scroll")?.booleanOrNull ?: defaults.pauseOnScroll,
        )
    }
}
