package com.fetch.tv.data.website.api

import com.fetch.tv.core.parental.KidsRules
import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.website.FetchServerAddress
import com.fetch.tv.data.website.ResolvedFetchServer
import com.fetch.tv.data.website.WebsiteList
import com.fetch.tv.data.website.WebsiteListItem
import com.fetch.tv.data.website.WebsitePlayback
import com.fetch.tv.data.website.WebsiteWatchState
import com.fetch.tv.data.website.websiteListDescription
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

// The Fetch website's API, shared by the desktop and Apple TV apps. The Android app has its own
// client and models in com.fetch.tv.data.website; these live apart so the names don't collide.

@Serializable
data class WebsiteSession(val serverUrl: String, val deviceToken: String, val deviceName: String) {
    override fun toString(): String = "WebsiteSession(serverUrl=$serverUrl, deviceName=$deviceName)"
}


@Serializable
data class WebsitePairingStart(
    val code: String,
    val pollSecret: String,
    val expiresAt: String,
    val intervalSec: Int = 3,
    /** The website's confirm page with the code filled in; null when it doesn't know its own address. */
    val confirmUrl: String? = null
)

@Serializable
data class WebsiteDevice(val id: String = "", val name: String = "")

@Serializable
data class WebsitePairingPollBody(val status: String = "", val token: String? = null, val device: WebsiteDevice? = null)

sealed interface WebsitePairingPoll {
    data object Pending : WebsitePairingPoll
    data object Expired : WebsitePairingPoll
    data class Approved(val token: String, val deviceName: String) : WebsitePairingPoll
}

/** A website profile's parental settings, which are set on the website while this computer is paired. */
@Serializable
data class WebsiteParental(
    val isKidsProfile: Boolean = false,
    val maxRating: String? = null,
    val allowUnrated: Boolean = true,
    /** A kids profile's rules (approved titles, screen time, bedtime); null until a TV or the website sets them. */
    val kidsRules: KidsRules? = null
)

/** A website profile in the slot it fills on this device (`devices/me/profiles`). */
@Serializable
data class WebsiteProfile(
    val slot: Int,
    val id: String,
    val name: String,
    val hasPin: Boolean = false,
    val avatarColorHex: String? = null,
    val avatarId: String? = null,
    val profileBackgroundId: String? = null,
    val usesPrimaryAddons: Boolean = false,
    val parental: WebsiteParental = WebsiteParental()
)

@Serializable
data class WebsiteProfiles(val profiles: List<WebsiteProfile> = emptyList())

@Serializable
data class WebsiteListsBody(val lists: List<WebsiteList> = emptyList())

@Serializable
data class WebsiteCreatedListBody(val list: WebsiteList)

@Serializable
data class WebsiteListItemsBody(val items: List<WebsiteListItem> = emptyList(), val nextCursor: String? = null)

@Serializable
data class WebsitePlaybackBody(val playback: List<WebsitePlayback> = emptyList())

/** One title of a website list, in the Stremio meta-preview shape the API answers with. */
@Serializable
data class WebsiteMeta(
    val id: String,
    val type: String = "movie",
    val name: String,
    val poster: String? = null,
    val year: Int? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    val rating: Double? = null
)

@Serializable
data class WebsiteMetasBody(val metas: List<WebsiteMeta> = emptyList())

@Serializable
data class WebsiteErrorBody(val error: String? = null, val code: String? = null, val retryAfterSec: Int? = null)

@Serializable
data class WebsiteVerifyBody(val profileToken: String? = null)

@Serializable
data class WebsiteSavedProfile(
    val profile: WebsiteProfile,
    /** False when the website answered 200 but left the edit out (a PIN-protected profile this computer hasn't unlocked). Missing on older websites means applied. */
    val applied: Boolean = true
)

@Serializable
data class WebsiteCollectionsBody(
    val collections: JsonArray = JsonArray(emptyList()),
    val updatedAt: String? = null,
    /** 0 when the website has none stored, and from a website older than collection versions. */
    val version: Int = 0
)

/** An addon in a profile's list on the website, as much of it as the apps read. */
@Serializable
data class WebsiteAddon(val manifestUrl: String, val enabled: Boolean = true, val name: String? = null)

@Serializable
data class WebsiteAddonsBody(
    val addons: List<WebsiteAddon> = emptyList(),
    /** Null when nobody has ever set this profile's addons on the website. */
    val updatedAt: String? = null,
    /** For `If-Match`; 0 from a website from before addon lists had versions, or that was never given one. */
    val version: Int = 0
)

/** One Home row on the website. [source] is only read, never sent back. */
@Serializable
data class WebsiteHomeRow(
    val key: String,
    val hidden: Boolean = false,
    /** The name shown for the row: a name given on a device or the website, else [defaultTitle]. */
    val title: String? = null,
    val source: String? = null,
    /** The name the row's catalog, list or folder gives it; only read, never sent. */
    val defaultTitle: String? = null,
    /** False for a row nobody has arranged yet, listed where it goes by default; only read, never sent. */
    val placed: Boolean = true
)

/** A profile's Home layout; [version] 0 means the website was never given one. */
@Serializable
data class WebsiteHomeLayout(val rows: List<WebsiteHomeRow> = emptyList(), val version: Int = 0)

/** The TV's settings blob as the website keeps it, with its version for `If-Match`. */
@Serializable
data class WebsiteTvSettings(val settings: JsonObject = JsonObject(emptyMap()), val version: Int = 0)

/**
 * A profile's API keys as the website keeps them, by name, with their version for `If-Match`.
 * [readable] is false when the website couldn't decrypt what it holds.
 */
/**
 * One entry of the website's calendar: an episode of a series the profile follows, or a film's
 * release (no season or episode). [airDate] is `YYYY-MM-DD`; [airsAt], when known, the instant.
 */
@Serializable
data class WebsiteCalendarEntry(
    val seriesImdbId: String,
    val seriesName: String,
    val poster: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeName: String? = null,
    val airDate: String,
    val overview: String? = null,
    val kind: String? = null,
    val still: String? = null,
    val backdrop: String? = null,
    val airsAt: String? = null,
    val watched: Boolean = false,
    /** `season`, `series` or `mid_season` for a finale. */
    val finale: String? = null
) {
    /** A film's release rather than an episode. */
    val isMovie: Boolean
        get() = kind == "movie" || (season == null && episode == null)
}

// The website's own stats page, read as it is, so the TV shows the numbers the website does.

/** `/watch/stats`: totals over the profile's whole history. */
@Serializable
data class WebsiteWatchStats(
    val totalMovies: Int = 0,
    val totalEpisodes: Int = 0,
    val totalPlays: Int = 0,
    val playsThisWeek: Int = 0
)

/** One calendar month of plays; [month] is `YYYY-MM`. */
@Serializable
data class WebsiteMonthlyCount(val month: String, val movies: Int = 0, val episodes: Int = 0) {
    val total: Int get() = movies + episodes
}

@Serializable
data class WebsiteGenreCount(val genre: String, val count: Int = 0)

/**
 * A watched or rated title. [rating] is out of ten: the community score in the detailed stats,
 * the profile's own rating in a year in review.
 */
@Serializable
data class WebsiteRatedTitle(
    val imdbId: String,
    val name: String? = null,
    val type: String = "movie",
    val rating: Double? = null,
    val poster: String? = null
)

/** `/watch/stats/detailed`: the last twelve months, streaks, genres and top-rated titles. */
@Serializable
data class WebsiteDetailedStats(
    val monthly: List<WebsiteMonthlyCount> = emptyList(),
    val genreDistribution: List<WebsiteGenreCount> = emptyList(),
    val currentStreak: Int = 0,
    val longestStreak: Int = 0,
    val topRated: List<WebsiteRatedTitle> = emptyList()
)

/** `/watch/stats/year/:year`. [busiestMonth] is 0-based, January being 0. */
@Serializable
data class WebsiteYearInReview(
    val year: Int,
    val totalMovies: Int = 0,
    val totalEpisodes: Int = 0,
    val totalRuntimeMinutes: Int = 0,
    val topGenres: List<WebsiteGenreCount> = emptyList(),
    val topRated: List<WebsiteRatedTitle> = emptyList(),
    val busiestMonth: Int? = null,
    val busiestMonthCount: Int = 0
)

@Serializable
data class WebsiteCalendarBody(val calendar: List<WebsiteCalendarEntry> = emptyList())

@Serializable
data class WebsiteProviderKeys(val keys: Map<String, String> = emptyMap(), val readable: Boolean = true, val version: Int = 0)

/** The website answered with an error; [code] is its machine-readable reason when it gave one. */
open class FetchWebsiteException(
    message: String,
    val status: Int,
    val code: String? = null,
    /** For a lockout (429): how long until the website takes another PIN. */
    val retryAfterSec: Int? = null,
    /** The profile whose PIN-protected edit the website left out (#1531), when that is why. */
    val lockedProfileName: String? = null
) : Exception(message) {
    /** A PIN-protected profile this computer hasn't unlocked, or whose profile token ran out. */
    val isProfileLocked: Boolean get() = code == PROFILE_LOCKED

    /** Adding a profile, or lifting a parental limit, from a profile that may not (a kids profile). */
    val needsParentalAuthority: Boolean get() = code == PARENTAL_AUTHORITY_REQUIRED

    /** A profile edit the website left out because that profile's PIN wasn't entered here (#1531). */
    val isProfileLockedForEdit: Boolean get() = lockedProfileName != null

    /** A profile push for a website profile that has left its slot since this computer last looked (#1521). */
    val isSlotChanged: Boolean get() = status == 409 && code == SLOT_CHANGED

    /** A save the website refused because what it holds changed since the version sent (`If-Match`). */
    val isVersionConflict: Boolean get() = status == 412

    companion object {
        const val PROFILE_LOCKED = "profile_verification_required"
        const val PARENTAL_AUTHORITY_REQUIRED = "parental_authority_required"
        const val SLOT_CHANGED = "slot_changed"
    }
}

/** A list of a PIN-protected website profile, asked for before its PIN was entered here. */
class WebsiteProfileLockedException(val slot: Int, val profileName: String) :
    Exception("$profileName is locked on the Fetch website. Enter its PIN to show this list.")

/** A profile edit the website left out because the profile's PIN wasn't entered here (#1531). */
class WebsiteProfileLockedForEditException(val profileName: String) : FetchWebsiteException(
    "$profileName is PIN-protected on the Fetch website. Open it on this computer and enter its PIN to change it here.",
    status = 200,
    code = FetchWebsiteException.PROFILE_LOCKED,
    lockedProfileName = profileName
)

/** The website no longer takes this computer's token: it was revoked there. */
class FetchWebsiteSignedOutException : Exception("This computer was signed out from the Fetch website")

/**
 * A Fetch website's API, as the TV's `FetchWebsiteClient` calls it: pairing by a code confirmed
 * on the website, then the device token as a bearer. A bearer 401 on any call means the website
 * revoked this computer, and [onSignedOut] ends the session, unless that session has already
 * ended (signed out, or replaced by pairing again) while the call was out. With
 * [dropStaleAnswers], any answer to an ended session is dropped unread, as a sign-out (the
 * desktop guards its own writes by session generation instead). [probeTimeoutMs] is how long
 * [resolveServer] waits for each address it tries.
 */
class FetchWebsiteClient(
    private val http: HttpTransport,
    private val session: () -> WebsiteSession?,
    private val probeTimeoutMs: Long = PROBE_TIMEOUT_MS,
    private val dropStaleAnswers: Boolean = false,
    private val onSignedOut: () -> Unit = {}
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    suspend fun startPairing(serverUrl: String, deviceName: String): WebsitePairingStart {
        val body = buildJsonObject { put("name", deviceName) }.toString()
        val response = http.execute(HttpRequest("POST", endpoint(serverUrl, "devices/pair/start"), body = body))
        ensureOk(response, session = false)
        return json.decodeFromString(WebsitePairingStart.serializer(), response.body)
    }

    /** [check]: the characters this device added to a hub code itself ([PairingHubClient.newCheck]). */
    suspend fun pollPairing(serverUrl: String, pollSecret: String, check: String? = null): WebsitePairingPoll {
        val headers = buildMap {
            put("x-pairing-secret", pollSecret)
            if (check != null) put("x-pairing-check", check)
        }
        val response = http.execute(HttpRequest.get(endpoint(serverUrl, "devices/pair/poll"), headers))
        return when (response.code) {
            202 -> WebsitePairingPoll.Pending
            404 -> WebsitePairingPoll.Expired
            else -> {
                ensureOk(response, session = false)
                val body = json.decodeFromString(WebsitePairingPollBody.serializer(), response.body)
                val token = body.token
                if (body.status == "approved" && token != null) WebsitePairingPoll.Approved(token, body.device?.name.orEmpty())
                else WebsitePairingPoll.Pending
            }
        }
    }

    /**
     * The API behind whatever someone typed: the API's own address, or the address they open
     * the website at (see [FetchServerAddress]). Null when nothing there answers as a Fetch API.
     */
    suspend fun resolveServer(address: String): ResolvedFetchServer? =
        FetchServerAddress.resolveSuspending(address) { url ->
            try {
                withTimeoutOrNull(probeTimeoutMs) { http.execute(HttpRequest.get(url)) }?.takeIf { it.isSuccessful }?.body
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    /** Whether this computer is still signed in; a revoked token ends the session. */
    suspend fun checkSession(): Boolean = try {
        authedText("devices/me")
        true
    } catch (_: FetchWebsiteSignedOutException) {
        false
    }

    suspend fun profiles(): List<WebsiteProfile> =
        json.decodeFromString(WebsiteProfiles.serializer(), authedText("devices/me/profiles")).profiles

    /**
     * Creates or updates the website profile in [slot] (`PUT devices/me/profiles/:slot`). Never a PIN.
     *
     * [actingProfileId] is the website profile in use on this computer, with [actingToken] if it
     * has a PIN: the website asks who is adding a profile or lifting a limit, as it does of its own
     * pages. [targetToken] is the token of the profile being changed, when that one has a PIN.
     */
    suspend fun putProfile(
        slot: Int,
        body: JsonObject,
        actingProfileId: String? = null,
        actingToken: String? = null,
        targetToken: String? = null
    ): WebsiteSavedProfile =
        json.decodeFromString(
            WebsiteSavedProfile.serializer(),
            authedText(
                "devices/me/profiles/$slot", "PUT", body.toString(),
                profileId = actingProfileId, profileToken = actingToken, targetProfileToken = targetToken
            )
        )

    /**
     * Deletes a website profile. One with a PIN needs its token ([profileToken]) or, from
     * another profile, its [currentPin]; a 401 means that PIN was wrong.
     */
    suspend fun deleteProfile(profileId: String, profileToken: String?, currentPin: String? = null) {
        val body = currentPin?.takeIf { it.isNotBlank() }?.let { buildJsonObject { put("currentPin", it) }.toString() }
        authedText("profiles/$profileId", "DELETE", body, profileId = profileId, profileToken = profileToken)
    }

    /** Checks a PIN with the website: the profile token on success, null for a wrong PIN. */
    suspend fun verifyPin(profileId: String, pin: String): String? = try {
        val body = buildJsonObject { put("pin", pin) }.toString()
        json.decodeFromString(WebsiteVerifyBody.serializer(), authedText("profiles/$profileId/verify", "POST", body)).profileToken
    } catch (e: FetchWebsiteException) {
        if (e.status == 401) null else throw e
    }

    /** Sets (or with null, removes) a profile's PIN; a 401 means the website wants [currentPin]. */
    suspend fun setPin(profileId: String, pin: String?, currentPin: String?, profileToken: String?) {
        val body = buildJsonObject {
            if (pin == null) put("pin", JsonNull) else put("pin", pin)
            if (!currentPin.isNullOrBlank()) put("currentPin", currentPin)
        }.toString()
        authedText("profiles/$profileId", "PATCH", body, profileId = profileId, profileToken = profileToken)
    }

    suspend fun lists(profileId: String, profileToken: String? = null): List<WebsiteList> =
        json.decodeFromString(WebsiteListsBody.serializer(), authedText("lists", profileId = profileId, profileToken = profileToken)).lists

    /** One of the profile's website lists of [type] (`movie` or `series`), for a collection source. */
    suspend fun listMetas(profileId: String, listId: String, type: String, profileToken: String? = null): List<MetaPreview> =
        json.decodeFromString(
            WebsiteMetasBody.serializer(),
            authedText(
                "stremio/list/${encode(listId)}?type=$type&limit=100&profileId=${encode(profileId)}",
                profileId = profileId,
                profileToken = profileToken
            )
        ).metas.map { it.toPreview() }

    /** The profile's collections in the TV's format, when they were last saved (null: never) and their version. */
    suspend fun collections(profileId: String, profileToken: String?): WebsiteCollectionsBody =
        json.decodeFromString(
            WebsiteCollectionsBody.serializer(),
            authedText("collections", profileId = profileId, profileToken = profileToken)
        )

    /** Saves the collections as the next version after [version]; a 412 means they changed since (#669). */
    suspend fun putCollections(
        profileId: String,
        profileToken: String?,
        collections: JsonArray,
        version: Int
    ): WebsiteCollectionsBody {
        val body = buildJsonObject { put("collections", collections) }.toString()
        return json.decodeFromString(
            WebsiteCollectionsBody.serializer(),
            authedText("collections", "PUT", body, profileId = profileId, profileToken = profileToken, ifMatch = version)
        )
    }

    // --- What the apps run, per profile (the TV's FetchWebsiteClient) ---

    suspend fun addons(profileId: String, profileToken: String?): WebsiteAddonsBody =
        json.decodeFromString(WebsiteAddonsBody.serializer(), authedText("profiles/$profileId/addons", profileToken = profileToken))

    /**
     * Replaces the profile's whole addon list, in order, as the version after [version] when one
     * is given; a 412 then means the list changed since (#1522). Without one it replaces whatever
     * is there. Answers with what the website saved.
     */
    suspend fun putAddons(profileId: String, profileToken: String?, addons: List<WebsiteAddon>, version: Int? = null): WebsiteAddonsBody {
        val body = buildJsonObject {
            put("addons", json.encodeToJsonElement(ListSerializer(WebsiteAddon.serializer()), addons))
        }.toString()
        val text = authedText("profiles/$profileId/addons", "PUT", body, profileToken = profileToken, ifMatch = version)
        // A website from before versions may answer with less; what was sent is what it holds.
        return runCatching { json.decodeFromString(WebsiteAddonsBody.serializer(), text) }.getOrNull()
            ?.takeIf { it.version > 0 || it.addons.isNotEmpty() }
            ?: WebsiteAddonsBody(addons = addons, version = 0)
    }

    suspend fun homeLayout(profileId: String, profileToken: String?): WebsiteHomeLayout =
        json.decodeFromString(WebsiteHomeLayout.serializer(), authedText("profiles/$profileId/home-layout", profileToken = profileToken))

    /** Saves the layout as the next version after [version]; a 412 means it changed since. */
    suspend fun putHomeLayout(profileId: String, profileToken: String?, rows: List<WebsiteHomeRow>, version: Int): WebsiteHomeLayout {
        val body = buildJsonObject {
            put("rows", json.encodeToJsonElement(ListSerializer(WebsiteHomeRow.serializer()), rows))
        }.toString()
        return json.decodeFromString(
            WebsiteHomeLayout.serializer(),
            authedText("profiles/$profileId/home-layout", "PUT", body, profileToken = profileToken, ifMatch = version)
        )
    }

    suspend fun tvSettings(profileId: String, profileToken: String?): WebsiteTvSettings =
        json.decodeFromString(WebsiteTvSettings.serializer(), authedText("profiles/$profileId/settings/tv", profileToken = profileToken))

    /** Saves the settings blob as the next version after [version]; a 412 means it changed since. */
    suspend fun putTvSettings(profileId: String, profileToken: String?, settings: JsonObject, version: Int): WebsiteTvSettings {
        val body = buildJsonObject { put("settings", settings) }.toString()
        return json.decodeFromString(
            WebsiteTvSettings.serializer(),
            authedText("profiles/$profileId/settings/tv", "PUT", body, profileToken = profileToken, ifMatch = version)
        )
    }

    /** The profile's API keys (`/profiles/:id/provider-keys`), which only a paired device can read. */
    suspend fun providerKeys(profileId: String, profileToken: String?): WebsiteProviderKeys =
        json.decodeFromString(WebsiteProviderKeys.serializer(), authedText("profiles/$profileId/provider-keys", profileToken = profileToken))

    /** Saves the profile's API keys as the next version after [version]; a 412 means they changed since. */
    suspend fun putProviderKeys(profileId: String, profileToken: String?, keys: Map<String, String>, version: Int): WebsiteProviderKeys {
        val body = buildJsonObject { put("keys", JsonObject(keys.mapValues { JsonPrimitive(it.value) })) }.toString()
        return json.decodeFromString(
            WebsiteProviderKeys.serializer(),
            authedText("profiles/$profileId/provider-keys", "PUT", body, profileToken = profileToken, ifMatch = version)
        )
    }

    /**
     * Tells the website which build this is and how the last sync went, for its overview.
     * [profileId] is the website profile the sync was for, as on TV.
     */
    suspend fun reportSync(appVersion: String, flavor: String, ok: Boolean, error: String?, profileId: String? = null) {
        val body = buildJsonObject {
            put("appVersion", appVersion)
            put("flavor", flavor)
            put("ok", ok)
            if (!ok && !error.isNullOrBlank()) put("error", error.take(MAX_REPORTED_ERROR_LENGTH))
        }.toString()
        authedText("devices/me/report", "PUT", body, profileId = profileId)
    }

    // --- Ask a helper (see FetchWebsiteHelp.kt) ---

    /** Starts a session for the profile in [profileSlot] (ending any this device had) and returns its code. */
    suspend fun startHelp(profileSlot: Int, report: WebsiteHelpReport?, profileToken: String? = null): WebsiteHelpStart {
        val body = buildJsonObject {
            put("profileSlot", profileSlot)
            if (report != null) put("report", json.encodeToJsonElement(WebsiteHelpReport.serializer(), WebsiteHelpReportLimits.fit(report, json)))
        }.toString()
        return json.decodeFromString(WebsiteHelpStart.serializer(), authedText("devices/me/help", "POST", body, profileToken = profileToken))
    }

    /** The open session, or null once it ended (Stop, the hour, or another start). */
    suspend fun helpSession(): WebsiteHelpSession? =
        json.decodeFromString(WebsiteHelpSessionBody.serializer(), authedText("devices/me/help")).session

    suspend fun putHelpReport(report: WebsiteHelpReport) {
        val body = buildJsonObject {
            put("report", json.encodeToJsonElement(WebsiteHelpReport.serializer(), WebsiteHelpReportLimits.fit(report, json)))
        }.toString()
        authedText("devices/me/help/report", "PUT", body)
    }

    suspend fun stopHelp() {
        authedText("devices/me/help", "DELETE")
    }

    // --- Watch state and lists (the website as a tracking provider, as the TV calls it) ---
    //
    // Every call names the website profile by `x-profile-id`, as its watch and list routes expect.

    /** The profile's resume points, newest first. */
    suspend fun playback(profileId: String, profileToken: String?): List<WebsitePlayback> =
        json.decodeFromString(WebsitePlaybackBody.serializer(), authedText("playback?limit=200", profileId = profileId, profileToken = profileToken)).playback

    /** Saves where playback is now; a resume point, never a watch. False when the website kept a finish just recorded instead. */
    suspend fun putPlayback(profileId: String, profileToken: String?, body: JsonObject): Boolean {
        val answer = authedText("playback", "PUT", body.toString(), profileId = profileId, profileToken = profileToken)
        return runCatching { json.parseToJsonElement(answer).jsonObject["playback"] }.getOrNull() != JsonNull
    }

    /** Drops a resume point; one that is already gone (404) counts as dropped. */
    suspend fun deletePlayback(profileId: String, profileToken: String?, playbackId: String) {
        try {
            authedText("playback/${encode(playbackId)}", "DELETE", profileId = profileId, profileToken = profileToken)
        } catch (e: FetchWebsiteException) {
            if (e.status != 404) throw e
        }
    }

    /** [action] is `start`, `pause` or `stop`; a stop at 80% or more records the watch on the website. */
    suspend fun scrobble(profileId: String, profileToken: String?, action: String, body: JsonObject) {
        authedText("scrobble/$action", "POST", body.toString(), profileId = profileId, profileToken = profileToken)
    }

    suspend fun watchState(profileId: String, profileToken: String?): WebsiteWatchState =
        json.decodeFromString(WebsiteWatchState.serializer(), authedText("watch/state", profileId = profileId, profileToken = profileToken))

    suspend fun recordWatch(profileId: String, profileToken: String?, body: JsonObject) {
        authedText("watch", "POST", body.toString(), profileId = profileId, profileToken = profileToken)
    }

    suspend fun unwatchMovie(profileId: String, profileToken: String?, imdbId: String) {
        authedText("watch/movie/${encode(imdbId)}", "DELETE", profileId = profileId, profileToken = profileToken)
    }

    suspend fun unwatchEpisode(profileId: String, profileToken: String?, imdbId: String, season: Int, episode: Int) {
        authedText("series/${encode(imdbId)}/season/$season/episode/$episode/watch", "DELETE", profileId = profileId, profileToken = profileToken)
    }

    /**
     * The profile's calendar: [days] days from [start] (`YYYY-MM-DD`; the website's today when
     * null), at most [MAX_CALENDAR_DAYS].
     */
    suspend fun calendar(profileId: String, profileToken: String?, days: Int, start: String? = null): List<WebsiteCalendarEntry> {
        val path = "calendar?days=${days.coerceIn(1, MAX_CALENDAR_DAYS)}" + (start?.let { "&start=${encode(it)}" } ?: "")
        return json.decodeFromString(WebsiteCalendarBody.serializer(), authedText(path, profileId = profileId, profileToken = profileToken)).calendar
    }

    suspend fun watchStats(profileId: String, profileToken: String?): WebsiteWatchStats =
        json.decodeFromString(WebsiteWatchStats.serializer(), authedText("watch/stats", profileId = profileId, profileToken = profileToken))

    suspend fun detailedStats(profileId: String, profileToken: String?): WebsiteDetailedStats =
        json.decodeFromString(WebsiteDetailedStats.serializer(), authedText("watch/stats/detailed", profileId = profileId, profileToken = profileToken))

    suspend fun yearInReview(profileId: String, profileToken: String?, year: Int): WebsiteYearInReview =
        json.decodeFromString(WebsiteYearInReview.serializer(), authedText("watch/stats/year/$year", profileId = profileId, profileToken = profileToken))

    /** Every item of one list, a page at a time, in the website's own order. */
    suspend fun listItems(profileId: String, profileToken: String?, listId: String): List<WebsiteListItem> {
        val items = mutableListOf<WebsiteListItem>()
        var cursor: String? = null
        repeat(MAX_LIST_PAGES) {
            val path = "lists/${encode(listId)}/items?limit=$LIST_PAGE_SIZE" + (cursor?.let { "&cursor=${encode(it)}" } ?: "")
            val page = json.decodeFromString(WebsiteListItemsBody.serializer(), authedText(path, profileId = profileId, profileToken = profileToken))
            items += page.items
            cursor = page.nextCursor ?: return items
        }
        return items
    }

    suspend fun createList(profileId: String, profileToken: String?, name: String, description: String? = null): WebsiteList {
        val body = buildJsonObject {
            put("name", name)
            put("kind", "custom")
            websiteListDescription(description)?.takeIf { it.isNotEmpty() }?.let { put("description", it) }
        }.toString()
        return json.decodeFromString(
            WebsiteCreatedListBody.serializer(),
            authedText("lists", "POST", body, profileId = profileId, profileToken = profileToken)
        ).list
    }

    /** Renames a list and sets its description; a null or blank [description] clears it. */
    suspend fun updateList(profileId: String, profileToken: String?, listId: String, name: String, description: String?) {
        val body = buildJsonObject {
            put("name", name)
            put("description", websiteListDescription(description).orEmpty())
        }.toString()
        authedText("lists/${encode(listId)}", "PATCH", body, profileId = profileId, profileToken = profileToken)
    }

    suspend fun deleteList(profileId: String, profileToken: String?, listId: String) {
        authedText("lists/${encode(listId)}", "DELETE", profileId = profileId, profileToken = profileToken)
    }

    /** Adds a title to a list; one that is already there (409) counts as added. */
    suspend fun addListItem(profileId: String, profileToken: String?, listId: String, type: String, imdbId: String, title: String?) {
        val body = buildJsonObject {
            put("type", type)
            put("imdbId", imdbId)
            if (!title.isNullOrBlank()) put("title", title)
        }.toString()
        try {
            authedText("lists/${encode(listId)}/items", "POST", body, profileId = profileId, profileToken = profileToken)
        } catch (e: FetchWebsiteException) {
            if (e.status != 409) throw e
        }
    }

    /** Removes a title from a list; one that is already gone (404) counts as removed. */
    suspend fun removeListItem(profileId: String, profileToken: String?, listId: String, type: String, imdbId: String) {
        try {
            authedText("lists/${encode(listId)}/items/$type/${encode(imdbId)}", "DELETE", profileId = profileId, profileToken = profileToken)
        } catch (e: FetchWebsiteException) {
            if (e.status != 404) throw e
        }
    }

    private suspend fun authedText(
        path: String,
        method: String = "GET",
        body: String? = null,
        profileId: String? = null,
        profileToken: String? = null,
        ifMatch: Int? = null,
        targetProfileToken: String? = null
    ): String {
        val current = session() ?: throw FetchWebsiteSignedOutException()
        val headers = buildMap {
            put("Authorization", "Bearer ${current.deviceToken}")
            if (profileId != null) put("x-profile-id", profileId)
            if (!profileToken.isNullOrBlank()) put("x-profile-token", profileToken)
            if (!targetProfileToken.isNullOrBlank()) put("x-target-profile-token", targetProfileToken)
            if (ifMatch != null) put("If-Match", "\"$ifMatch\"")
        }
        val response = http.execute(HttpRequest(method, endpoint(current.serverUrl, path), headers, body))
        // Signed out or paired again while this was on its way: its 401 belongs to a session
        // that is gone, and mustn't end the one in use now.
        val now = session()
        val ended = now == null || now.serverUrl != current.serverUrl || now.deviceToken != current.deviceToken
        if (ended && (dropStaleAnswers || response.code == 401)) throw FetchWebsiteSignedOutException()
        ensureOk(response, session = true)
        return response.body
    }

    /**
     * Whether a `WWW-Authenticate` value lists a Bearer challenge, wherever it sits among the
     * others (`Basic realm="x", Bearer error="invalid_token"`). A parameter (`error="..."`) is not
     * a scheme, so only words without `=` count.
     */
    private fun offersBearer(header: String?): Boolean =
        header?.split(',')?.any { part ->
            val scheme = part.trim().substringBefore(' ')
            !scheme.contains('=') && scheme.equals("Bearer", ignoreCase = true)
        } == true

    /** Throws for anything but a 2xx; a bearer 401 ends the session, as on TV. */
    private fun ensureOk(response: HttpResponse, session: Boolean) {
        if (response.isSuccessful) return
        if (session && response.code == 401 && offersBearer(response.header("WWW-Authenticate"))) {
            onSignedOut()
            throw FetchWebsiteSignedOutException()
        }
        val parsed = runCatching { json.decodeFromString(WebsiteErrorBody.serializer(), response.body) }.getOrNull()
        throw FetchWebsiteException(
            parsed?.error ?: "The Fetch website answered ${response.code}",
            response.code,
            parsed?.code,
            parsed?.retryAfterSec
        )
    }

    private fun WebsiteMeta.toPreview(): MetaPreview {
        val rawType = if (type == "series") "series" else "movie"
        return MetaPreview(
            id = id,
            type = ContentType.fromString(rawType),
            rawType = rawType,
            name = name,
            poster = poster,
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = description,
            releaseInfo = year?.toString(),
            imdbRating = rating?.toFloat(),
            genres = genres,
            imdbId = id.takeIf { it.startsWith("tt") }
        )
    }

    companion object {
        /** How long [resolveServer] waits for each address it tries, unless told otherwise. */
        const val PROBE_TIMEOUT_MS = 5_000L

        private fun encode(value: String): String = formUrlEncode(value).replace("+", "%20")

        /** The website keeps 500 characters of a sync error; this only bounds the request. */
        private const val MAX_REPORTED_ERROR_LENGTH = 2_000

        /** The website's largest list page; a list longer than [MAX_LIST_PAGES] of them is cut off, as on TV. */
        private const val LIST_PAGE_SIZE = 500
        private const val MAX_LIST_PAGES = 20

        /** The longest calendar the website reads at once. */
        const val MAX_CALENDAR_DAYS = 90

        /**
         * An address someone typed, tidied: a scheme added when missing (`http://` for a host
         * on the local network, `https://` for any other, as on TV), trailing slashes dropped.
         */
        fun normalizeServerUrl(raw: String): String? = FetchServerAddress.normalize(raw)

        internal fun endpoint(serverUrl: String, path: String): String = "${serverUrl.trimEnd('/')}/$path"
    }
}
