package com.fetch.tv.data.website

import com.fetch.tv.BuildConfig
import com.fetch.tv.core.network.SharedHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import com.fetch.tv.core.util.runSuspendCatching

/** The website answered with an error; [code] is its machine-readable reason when it gave one. */
open class FetchWebsiteException(
    message: String,
    val status: Int,
    val code: String? = null,
    /** For a lockout (429): how long until the website takes another attempt. */
    val retryAfterSec: Int? = null
) : Exception(message) {
    /** Adding a profile, or lifting a parental limit, from a profile that may not (a kids profile). */
    val needsParentalAuthority: Boolean get() = code == PARENTAL_AUTHORITY_REQUIRED

    /** A profile push named a profile that the website no longer has in that slot (#1521). */
    val isSlotChanged: Boolean get() = code == SLOT_CHANGED

    private companion object {
        const val PARENTAL_AUTHORITY_REQUIRED = "parental_authority_required"
        const val SLOT_CHANGED = "slot_changed"
    }
}

/** The website no longer accepts this TV's token: it was revoked. */
class FetchWebsiteSignedOutException : Exception("This TV was signed out from the Fetch website")

/**
 * HTTP to a Fetch website's API. Pairing calls take the server address explicitly (there is
 * no session yet); everything else uses the stored session, and a bearer 401 on any of them
 * ends that session, which is how the TV notices it was revoked.
 */
@Singleton
class FetchWebsiteClient internal constructor(
    private val store: FetchWebsiteStore,
    private val http: OkHttpClient,
    /** Sent on every request, so the server can turn away a build it no longer serves (#639). */
    private val appVersion: String = BuildConfig.VERSION_NAME
) {
    @Inject
    constructor(store: FetchWebsiteStore) : this(
        store,
        SharedHttpClient.root.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            // An https:// website redirecting to http:// would carry the pairing secret and
            // device token along in the clear; the probe and resolver clients inherit this.
            .followSslRedirects(false)
            .build()
    )

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    // An address that doesn't answer quickly isn't the one to pair with.
    private val probe: OkHttpClient by lazy {
        http.newBuilder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS).build()
    }

    // Finding the API behind a typed address may cross the internet, so it waits a little
    // longer than the LAN probe, but not so long that a wrong guess stalls the TV.
    private val resolver: OkHttpClient by lazy {
        http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
    }

    // ─── Pairing ───

    suspend fun startPairing(serverUrl: String, deviceName: String): WebsitePairingStart = call {
        val body = buildJsonObject { put("name", deviceName) }.toString()
        val request = Request.Builder()
            .header(FetchWebsiteCompatibility.APP_VERSION_HEADER, appVersion)
            .url(endpoint(serverUrl, "devices/pair/start"))
            .post(body.toRequestBody(JSON))
            .build()
        http.newCall(request).execute().use { response ->
            ensureOk(response, session = false)
            json.decodeFromString(WebsitePairingStart.serializer(), response.body?.string().orEmpty())
        }
    }

    /** [check]: the characters this TV added to a hub code itself ([PairingHubClient.newCheck]). */
    suspend fun pollPairing(serverUrl: String, pollSecret: String, check: String? = null): WebsitePairingPoll = call {
        val request = Request.Builder()
            .header(FetchWebsiteCompatibility.APP_VERSION_HEADER, appVersion)
            .url(endpoint(serverUrl, "devices/pair/poll"))
            .header("x-pairing-secret", pollSecret)
            .apply { if (check != null) header("x-pairing-check", check) }
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            when (response.code) {
                202 -> WebsitePairingPoll.Pending
                404 -> WebsitePairingPoll.Expired
                else -> {
                    ensureOk(response, session = false)
                    val body = json.decodeFromString(WebsitePairingPollBody.serializer(), response.body?.string().orEmpty())
                    val token = body.token
                    if (body.status == "approved" && token != null) {
                        WebsitePairingPoll.Approved(token, body.device?.name.orEmpty())
                    } else {
                        WebsitePairingPoll.Pending
                    }
                }
            }
        }
    }

    // ─── The pairing hub (watchfetch.tv) ───

    private val hub: FetchPairingHub by lazy { FetchPairingHub(resolver) }

    /** A code from the pairing hub, for a TV that doesn't know its website's address. */
    suspend fun startHubPairing(deviceName: String, handoffHash: String): HubPairingStart = call {
        hub.start(deviceName, handoffHash)
    }

    suspend fun pollHubPairing(pollSecret: String): HubPairingPoll = call { hub.poll(pollSecret) }

    /** Whether a Fetch website's API answers at [serverUrl]; a quick check before offering it. */
    suspend fun answers(serverUrl: String): Boolean = call {
        val request = Request.Builder().url(endpoint(serverUrl, "health")).get().build()
        runSuspendCatching { probe.newCall(request).execute().use { it.isSuccessful } }.getOrDefault(false)
    }

    /**
     * The API behind whatever someone typed: the API's own address, or the address they open
     * the website at (see [FetchServerAddress]). Null when nothing there answers as a Fetch API.
     */
    suspend fun resolveServer(address: String): ResolvedFetchServer? = call {
        FetchServerAddress.resolve(address) { url ->
            runSuspendCatching {
                val request = Request.Builder().url(url).get().build()
                resolver.newCall(request).execute().use { response ->
                    if (response.isSuccessful) response.body?.string() else null
                }
            }.getOrNull()
        }
    }

    /**
     * The paired server's `GET /version` (#639). A server too old to have the route answers 404
     * and reads as [WebsiteServerVersion.LEGACY]; anything else that isn't a 2xx throws, so a
     * server that is merely down isn't mistaken for an old one.
     */
    suspend fun serverVersion(): WebsiteServerVersion = call {
        val session = store.session.value ?: throw FetchWebsiteSignedOutException()
        val request = Request.Builder()
            .url(endpoint(session.serverUrl, "version"))
            .header(FetchWebsiteCompatibility.APP_VERSION_HEADER, appVersion)
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            if (response.code == 404) return@use WebsiteServerVersion.LEGACY
            ensureOk(response, session = false)
            json.decodeFromString(WebsiteServerVersion.serializer(), response.body?.string().orEmpty())
        }
    }

    // ─── Signed in ───

    /** Asks the website whether this TV is still signed in. Ends the session if it isn't. */
    suspend fun checkSession(): Boolean = try {
        authed("devices/me").use { true }
    } catch (error: FetchWebsiteSignedOutException) {
        false
    }

    suspend fun profiles(): List<WebsiteSlottedProfile> =
        authed("devices/me/profiles").use { response ->
            json.decodeFromString(WebsiteSlottedProfiles.serializer(), response.body?.string().orEmpty()).profiles
        }

    /**
     * Creates or updates the website profile in [slot]. [actingProfileId] is the website profile
     * in use on this TV, with [actingToken] if it has a PIN: the website asks who is adding a
     * profile or lifting a limit, as it does of its own pages. [targetToken] is the token of the
     * profile being changed, when that one has a PIN.
     */
    suspend fun putProfile(
        slot: Int,
        body: JsonObject,
        actingProfileId: String? = null,
        actingToken: String? = null,
        targetToken: String? = null
    ): WebsiteSlottedProfile =
        authed(
            "devices/me/profiles/$slot",
            method = "PUT",
            body = body.toString(),
            profileId = actingProfileId,
            profileToken = actingToken,
            targetProfileToken = targetToken
        ).use { response ->
            val wrapper = json.parseToJsonElement(response.body?.string().orEmpty()) as JsonObject
            json.decodeFromJsonElement(WebsiteSlottedProfile.serializer(), wrapper.getValue("profile"))
        }

    suspend fun deleteProfile(profileId: String, profileToken: String?) {
        authed("profiles/$profileId", method = "DELETE", profileId = profileId, profileToken = profileToken).close()
    }

    /** Checks a PIN with the website; returns the profile token on success, null on a wrong PIN. */
    suspend fun verifyPin(profileId: String, pin: String): String? = try {
        val body = buildJsonObject { put("pin", pin) }.toString()
        authed("profiles/$profileId/verify", method = "POST", body = body).use { response ->
            json.decodeFromString(WebsiteVerifyBody.serializer(), response.body?.string().orEmpty()).profileToken
        }
    } catch (error: FetchWebsiteException) {
        if (error.status == 401) null else throw error
    }

    suspend fun setPin(profileId: String, pin: String?, currentPin: String?, profileToken: String?) {
        val body = buildJsonObject {
            if (pin == null) put("pin", JsonNull) else put("pin", pin)
            if (!currentPin.isNullOrBlank()) put("currentPin", currentPin)
        }.toString()
        authed(
            "profiles/$profileId",
            method = "PATCH",
            body = body,
            profileId = profileId,
            profileToken = profileToken
        ).close()
    }

    internal suspend fun collections(profileId: String, profileToken: String?): WebsiteCollectionsBody =
        authed("collections", profileId = profileId, profileToken = profileToken).use { response ->
            json.decodeFromString(WebsiteCollectionsBody.serializer(), response.body?.string().orEmpty())
        }

    /** Saves the collections as the next version after [version]; a 412 means they changed since (#669). */
    internal suspend fun putCollections(
        profileId: String,
        profileToken: String?,
        collections: JsonArray,
        version: Int
    ): WebsiteCollectionsBody {
        val body = buildJsonObject { put("collections", collections) }.toString()
        return authed(
            "collections",
            method = "PUT",
            body = body,
            profileId = profileId,
            profileToken = profileToken,
            ifMatch = version
        ).use { response ->
            json.decodeFromString(WebsiteCollectionsBody.serializer(), response.body?.string().orEmpty())
        }
    }

    // ─── What the TV runs, per profile ───

    suspend fun addons(profileId: String, profileToken: String?): WebsiteAddonsBody =
        authed(profilePath(profileId, "addons"), profileToken = profileToken).use { response ->
            json.decodeFromString(WebsiteAddonsBody.serializer(), response.body?.string().orEmpty())
        }

    /**
     * Replaces the profile's whole addon list, in order, and answers with what the website now
     * holds. With [version], only if the list is still at it: a 412 means it changed since (#1522).
     */
    suspend fun putAddons(
        profileId: String,
        profileToken: String?,
        addons: List<WebsiteAddon>,
        version: Int? = null
    ): WebsiteAddonsBody {
        val body = buildJsonObject {
            put("addons", json.encodeToJsonElement(ListSerializer(WebsiteAddon.serializer()), addons))
        }.toString()
        return authed(profilePath(profileId, "addons"), method = "PUT", body = body, profileToken = profileToken, ifMatch = version)
            .use { response -> json.decodeFromString(WebsiteAddonsBody.serializer(), response.body?.string().orEmpty()) }
    }

    suspend fun homeLayout(profileId: String, profileToken: String?): WebsiteHomeLayout =
        authed(profilePath(profileId, "home-layout"), profileToken = profileToken).use { response ->
            json.decodeFromString(WebsiteHomeLayout.serializer(), response.body?.string().orEmpty())
        }

    /** Saves the layout as the next version after [version]; a 412 means it changed since. */
    suspend fun putHomeLayout(
        profileId: String,
        profileToken: String?,
        rows: List<WebsiteHomeRow>,
        version: Int
    ): WebsiteHomeLayout {
        val body = buildJsonObject {
            put("rows", json.encodeToJsonElement(ListSerializer(WebsiteHomeRow.serializer()), rows))
        }.toString()
        return authed(
            profilePath(profileId, "home-layout"),
            method = "PUT",
            body = body,
            profileToken = profileToken,
            ifMatch = version
        ).use { response ->
            json.decodeFromString(WebsiteHomeLayout.serializer(), response.body?.string().orEmpty())
        }
    }

    suspend fun tvSettings(profileId: String, profileToken: String?): WebsiteTvSettings =
        authed(profilePath(profileId, "settings/tv"), profileToken = profileToken).use { response ->
            json.decodeFromString(WebsiteTvSettings.serializer(), response.body?.string().orEmpty())
        }

    /**
     * The version of the profile's settings on the website when it isn't [held], or null when
     * it is. Sends `If-None-Match`, so a current website answers an unchanged one with a bodiless
     * 304 (#1027); an older one sends the whole document, whose version is compared here.
     */
    suspend fun tvSettingsVersionIfChanged(profileId: String, profileToken: String?, held: Int): Int? {
        val response = try {
            authed(profilePath(profileId, "settings/tv"), profileToken = profileToken, ifNoneMatch = held)
        } catch (error: FetchWebsiteException) {
            if (error.status == 304) return null
            throw error
        }
        return response.use {
            val version = json.decodeFromString(WebsiteTvSettings.serializer(), it.body?.string().orEmpty()).version
            version.takeIf { v -> v != held }
        }
    }

    /** Saves the settings blob as the next version after [version]; a 412 means it changed since. */
    suspend fun putTvSettings(profileId: String, profileToken: String?, settings: JsonObject, version: Int): WebsiteTvSettings {
        val body = buildJsonObject { put("settings", settings) }.toString()
        return authed(
            profilePath(profileId, "settings/tv"),
            method = "PUT",
            body = body,
            profileToken = profileToken,
            ifMatch = version
        ).use { response ->
            json.decodeFromString(WebsiteTvSettings.serializer(), response.body?.string().orEmpty())
        }
    }

    /** The profile's API keys (`/profiles/:id/provider-keys`), which only a paired device can read. */
    suspend fun providerKeys(profileId: String, profileToken: String?): WebsiteProviderKeys =
        authed(profilePath(profileId, "provider-keys"), profileToken = profileToken).use { response ->
            json.decodeFromString(WebsiteProviderKeys.serializer(), response.body?.string().orEmpty())
        }

    /** Saves the profile's API keys as the next version after [version]; a 412 means they changed since. */
    suspend fun putProviderKeys(profileId: String, profileToken: String?, keys: Map<String, String>, version: Int): WebsiteProviderKeys {
        val body = buildJsonObject { put("keys", JsonObject(keys.mapValues { JsonPrimitive(it.value) })) }.toString()
        return authed(
            profilePath(profileId, "provider-keys"),
            method = "PUT",
            body = body,
            profileToken = profileToken,
            ifMatch = version
        ).use { response ->
            json.decodeFromString(WebsiteProviderKeys.serializer(), response.body?.string().orEmpty())
        }
    }

    /**
     * Tells the website which build this is and how the last sync went, for its overview.
     * [profileId] is the website profile the sync was for, so the website can say which
     * profile is open here and whether a saved change has reached it.
     */
    suspend fun reportSync(appVersion: String, flavor: String, ok: Boolean, error: String?, profileId: String? = null) {
        val body = buildJsonObject {
            put("appVersion", appVersion)
            put("flavor", flavor)
            put("ok", ok)
            if (!ok && !error.isNullOrBlank()) put("error", error.take(MAX_REPORTED_ERROR_LENGTH))
        }.toString()
        authed("devices/me/report", method = "PUT", body = body, profileId = profileId).close()
    }

    // ─── Ask a helper ───
    //
    // The person at the TV asks for help; someone signed in to the website types the code shown
    // and may then change the profile in [profileSlot] for up to an hour. See HelpSessionController.

    /** Starts a session for the profile in [profileSlot] (ending any this TV had) and returns its code. */
    suspend fun startHelp(profileSlot: Int, report: WebsiteHelpReport?, profileToken: String? = null): WebsiteHelpStart {
        val body = buildJsonObject {
            put("profileSlot", profileSlot)
            if (report != null) put("report", json.encodeToJsonElement(WebsiteHelpReport.serializer(), fitHelpReport(report)))
        }.toString()
        return authed("devices/me/help", method = "POST", body = body, profileToken = profileToken).use { response ->
            json.decodeFromString(WebsiteHelpStart.serializer(), call { response.body?.string().orEmpty() })
        }
    }

    /** The open session, or null once it ended (Stop, the hour, or another start). */
    suspend fun helpSession(): WebsiteHelpSession? =
        authed("devices/me/help").use { response ->
            json.decodeFromString(WebsiteHelpSessionBody.serializer(), call { response.body?.string().orEmpty() }).session
        }

    suspend fun putHelpReport(report: WebsiteHelpReport) {
        val body = buildJsonObject {
            put("report", json.encodeToJsonElement(WebsiteHelpReport.serializer(), fitHelpReport(report)))
        }.toString()
        authed("devices/me/help/report", method = "PUT", body = body).close()
    }

    /**
     * The report cut to what the website takes ([MAX_HELP_REPORT_BYTES]); one that fits is sent as
     * it is. Otherwise every field is first cut to what the website keeps of it anyway, so one very
     * long row or addon name can't hold the whole report over. Then addons at the end of the list
     * are left out, whole, rather than any address being shortened, which would stop the website
     * matching it to its addon (an address longer than the website keeps is left off). Rows at the
     * end go last, only if the report still doesn't fit.
     */
    internal fun fitHelpReport(report: WebsiteHelpReport): WebsiteHelpReport {
        fun size(candidate: WebsiteHelpReport) =
            json.encodeToString(WebsiteHelpReport.serializer(), candidate).toByteArray(Charsets.UTF_8).size
        if (size(report) <= MAX_HELP_REPORT_BYTES) return report
        val bounded = WebsiteHelpReport(
            rows = report.rows.take(HELP_REPORT_MAX_ROWS).map { row ->
                row.copy(
                    key = row.key.cutTo(HELP_REPORT_MAX_KEY),
                    title = row.title.cutTo(HELP_REPORT_MAX_TITLE),
                    detail = row.detail.cutTo(HELP_REPORT_MAX_DETAIL)
                )
            },
            addons = report.addons.take(HELP_REPORT_MAX_ADDONS).map { addon ->
                addon.copy(
                    name = addon.name.cutTo(HELP_REPORT_MAX_ADDON_NAME),
                    manifestUrl = addon.manifestUrl?.takeIf { it.length <= HELP_REPORT_MAX_ADDRESS }
                )
            },
            appVersion = report.appVersion?.cutTo(HELP_REPORT_MAX_APP_VERSION)
        )
        var candidate = bounded
        while (size(candidate) > MAX_HELP_REPORT_BYTES && candidate.addons.isNotEmpty()) {
            candidate = candidate.copy(addons = candidate.addons.dropLast(1))
        }
        while (size(candidate) > MAX_HELP_REPORT_BYTES && candidate.rows.isNotEmpty()) {
            candidate = candidate.copy(rows = candidate.rows.dropLast(1))
        }
        return candidate
    }

    /** At most [max] chars, as the website counts them, without splitting a character in two. */
    private fun String.cutTo(max: Int): String =
        if (length <= max) this else take(if (this[max - 1].isHighSurrogate()) max - 1 else max)

    suspend fun stopHelp() {
        authed("devices/me/help", method = "DELETE").close()
    }

    // ─── Watch state and lists ───
    //
    // The website as a tracking provider for the active profile. Every call names the website
    // profile by `x-profile-id`, as its watch and list routes expect.

    suspend fun playback(profileId: String, profileToken: String?): List<WebsitePlayback> =
        json.decodeFromString(
            WebsitePlaybackBody.serializer(),
            authedText("playback?limit=200", profileId = profileId, profileToken = profileToken)
        ).playback

    /** Saves where playback is now; a resume point, never a watch. */
    suspend fun putPlayback(profileId: String, profileToken: String?, body: JsonObject) {
        authed("playback", method = "PUT", body = body.toString(), profileId = profileId, profileToken = profileToken).close()
    }

    suspend fun deletePlayback(profileId: String, profileToken: String?, playbackId: String) {
        authed("playback/$playbackId", method = "DELETE", profileId = profileId, profileToken = profileToken).close()
    }

    /** `start`, `pause` or `stop`. A stop at 80% or more records the watch on the website. */
    suspend fun scrobble(profileId: String, profileToken: String?, action: String, body: JsonObject) {
        authed("scrobble/$action", method = "POST", body = body.toString(), profileId = profileId, profileToken = profileToken).close()
    }

    suspend fun watchState(profileId: String, profileToken: String?): WebsiteWatchState =
        json.decodeFromString(WebsiteWatchState.serializer(), authedText("watch/state", profileId = profileId, profileToken = profileToken))

    suspend fun recordWatch(profileId: String, profileToken: String?, body: JsonObject) {
        authed("watch", method = "POST", body = body.toString(), profileId = profileId, profileToken = profileToken).close()
    }

    suspend fun unwatchMovie(profileId: String, profileToken: String?, imdbId: String) {
        authed("watch/movie/${encode(imdbId)}", method = "DELETE", profileId = profileId, profileToken = profileToken).close()
    }

    suspend fun unwatchEpisode(profileId: String, profileToken: String?, imdbId: String, season: Int, episode: Int) {
        authed(
            "series/${encode(imdbId)}/season/$season/episode/$episode/watch",
            method = "DELETE",
            profileId = profileId,
            profileToken = profileToken
        ).close()
    }

    suspend fun lists(profileId: String, profileToken: String?): List<WebsiteList> =
        json.decodeFromString(WebsiteListsBody.serializer(), authedText("lists", profileId = profileId, profileToken = profileToken)).lists

    /** Every item of one list, a page at a time, in the website's own order. */
    suspend fun listItems(profileId: String, profileToken: String?, listId: String): List<WebsiteListItem> {
        val items = mutableListOf<WebsiteListItem>()
        var cursor: String? = null
        repeat(MAX_LIST_PAGES) {
            val path = "lists/$listId/items?limit=$LIST_PAGE_SIZE" + (cursor?.let { "&cursor=${encode(it)}" } ?: "")
            val page = json.decodeFromString(
                WebsiteListItemsBody.serializer(),
                authedText(path, profileId = profileId, profileToken = profileToken)
            )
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
            authedText("lists", method = "POST", body = body, profileId = profileId, profileToken = profileToken)
        ).list
    }

    /** Renames a list and sets its description; a null or blank [description] clears it. */
    suspend fun updateList(profileId: String, profileToken: String?, listId: String, name: String, description: String?) {
        val body = buildJsonObject {
            put("name", name)
            put("description", websiteListDescription(description).orEmpty())
        }.toString()
        authed("lists/$listId", method = "PATCH", body = body, profileId = profileId, profileToken = profileToken).close()
    }

    suspend fun deleteList(profileId: String, profileToken: String?, listId: String) {
        authed("lists/$listId", method = "DELETE", profileId = profileId, profileToken = profileToken).close()
    }

    /** Adds a title to a list; one that is already there (409) counts as added. */
    suspend fun addListItem(
        profileId: String,
        profileToken: String?,
        listId: String,
        type: String,
        imdbId: String,
        title: String?,
        poster: String? = null
    ) {
        val body = buildJsonObject {
            put("type", type)
            put("imdbId", imdbId)
            if (!title.isNullOrBlank()) put("title", title)
            putFetchWebsiteTitle(null, poster)
        }.toString()
        try {
            authed("lists/$listId/items", method = "POST", body = body, profileId = profileId, profileToken = profileToken).close()
        } catch (error: FetchWebsiteException) {
            if (error.status != 409) throw error
        }
    }

    /** Removes a title from a list; one that is already gone (404) counts as removed. */
    suspend fun removeListItem(profileId: String, profileToken: String?, listId: String, type: String, imdbId: String) {
        try {
            authed(
                "lists/$listId/items/$type/${encode(imdbId)}",
                method = "DELETE",
                profileId = profileId,
                profileToken = profileToken
            ).close()
        } catch (error: FetchWebsiteException) {
            if (error.status != 404) throw error
        }
    }

    /**
     * One type's titles from one of the profile's website lists, for a collection row, in the
     * list's own order ("My order" on the website). Paged, so a list longer than one page is
     * not cut off at it; up to [MAX_LIST_ROW_PAGES] pages.
     */
    internal suspend fun listMetas(
        profileId: String,
        profileToken: String?,
        listId: String,
        type: String
    ): List<WebsiteMeta> = pageBySkip<WebsiteMeta>(LIST_ROW_PAGE_SIZE, MAX_LIST_ROW_PAGES, key = { it.id }) { skip ->
        authed(
            "stremio/list/$listId?type=$type&limit=$LIST_ROW_PAGE_SIZE&skip=$skip&profileId=$profileId",
            profileId = profileId,
            profileToken = profileToken
        ).use { response ->
            json.decodeFromString(WebsiteMetasBody.serializer(), response.body?.string().orEmpty()).metas
        }
    }

    // ─── Stats and calendar ───

    suspend fun watchStats(profileId: String, profileToken: String?): WebsiteWatchStats =
        json.decodeFromString(WebsiteWatchStats.serializer(), authedText("watch/stats", profileId = profileId, profileToken = profileToken))

    suspend fun detailedStats(profileId: String, profileToken: String?): WebsiteDetailedStats =
        json.decodeFromString(
            WebsiteDetailedStats.serializer(),
            authedText("watch/stats/detailed", profileId = profileId, profileToken = profileToken)
        )

    suspend fun yearInReview(profileId: String, profileToken: String?, year: Int): WebsiteYearInReview =
        json.decodeFromString(
            WebsiteYearInReview.serializer(),
            authedText("watch/stats/year/$year", profileId = profileId, profileToken = profileToken)
        )

    /**
     * What airs in the [days] days from [start] (today when null; the website allows 1 to 90 days,
     * starting up to about a year back).
     */
    suspend fun calendar(
        profileId: String,
        profileToken: String?,
        days: Int,
        start: java.time.LocalDate? = null
    ): List<WebsiteCalendarEntry> {
        val query = buildString {
            append("calendar?days=").append(days.coerceIn(1, MAX_CALENDAR_DAYS))
            if (start != null) append("&start=").append(start)
        }
        return json.decodeFromString(
            WebsiteCalendarBody.serializer(),
            authedText(query, profileId = profileId, profileToken = profileToken)
        ).calendar
    }

    // ─── Plumbing ───

    private suspend fun authed(
        path: String,
        method: String = "GET",
        body: String? = null,
        profileId: String? = null,
        profileToken: String? = null,
        ifMatch: Int? = null,
        targetProfileToken: String? = null,
        ifNoneMatch: Int? = null
    ): Response = call {
        val session = store.session.value ?: throw FetchWebsiteSignedOutException()
        val builder = Request.Builder()
            .url(endpoint(session.serverUrl, path))
            .header("Authorization", "Bearer ${session.deviceToken}")
            .header(FetchWebsiteCompatibility.APP_VERSION_HEADER, appVersion)
            .method(method, body?.toRequestBody(JSON))
        if (profileId != null) builder.header("x-profile-id", profileId)
        if (!profileToken.isNullOrBlank()) builder.header("x-profile-token", profileToken)
        if (!targetProfileToken.isNullOrBlank()) builder.header("x-target-profile-token", targetProfileToken)
        if (ifMatch != null) builder.header("If-Match", "\"$ifMatch\"")
        if (ifNoneMatch != null) builder.header("If-None-Match", "\"$ifNoneMatch\"")
        val response = http.newCall(builder.build()).execute()
        try {
            ensureOk(response, session = true)
        } catch (error: Exception) {
            response.close()
            throw error
        }
        response
    }

    /**
     * [authed] with the body read on the IO dispatcher as well. The watch-state and list calls are
     * made from view-model scopes too, which run on the main thread, where reading a socket throws.
     */
    private suspend fun authedText(
        path: String,
        method: String = "GET",
        body: String? = null,
        profileId: String? = null,
        profileToken: String? = null
    ): String = authed(path, method, body, profileId, profileToken).use { response ->
        call { response.body?.string().orEmpty() }
    }

    /**
     * Throws for anything but a 2xx. A 401 carrying `WWW-Authenticate: Bearer` is the token
     * itself being refused, as opposed to a profile PIN check, and ends the session.
     */
    private fun ensureOk(response: Response, session: Boolean) {
        if (response.isSuccessful) return
        if (session && response.code == 401 && response.header("WWW-Authenticate")?.startsWith("Bearer") == true) {
            store.markSignedOutByWebsite()
            throw FetchWebsiteSignedOutException()
        }
        val parsed = runCatching {
            json.decodeFromString(WebsiteErrorBody.serializer(), response.body?.string().orEmpty())
        }.getOrNull()
        // The server no longer serves this build: one clear message, on the Account screen too.
        if (response.code == 426 && parsed?.code == FetchWebsiteCompatibility.TV_APP_TOO_OLD) {
            val mismatch = WebsiteVersionMismatch.TvAppTooOld(parsed.minTvApp)
            store.setVersionMismatch(mismatch)
            throw FetchWebsiteIncompatibleException(mismatch)
        }
        throw FetchWebsiteException(
            parsed?.error ?: "The Fetch website answered ${response.code}",
            response.code,
            parsed?.code,
            parsed?.retryAfterSec
        )
    }

    private suspend fun <T> call(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    companion object {
        private val JSON = "application/json".toMediaType()

        /** Under the website's 32 KiB for a report, with room for how it counts the bytes. */
        internal const val MAX_HELP_REPORT_BYTES = 30 * 1024

        // What the website keeps of each part of a report (`parseHelpReport` in the API's
        // lib/help-session.ts); the rest it would cut anyway.
        private const val HELP_REPORT_MAX_ROWS = 40
        private const val HELP_REPORT_MAX_KEY = 40
        private const val HELP_REPORT_MAX_TITLE = 200
        private const val HELP_REPORT_MAX_DETAIL = 600
        private const val HELP_REPORT_MAX_ADDONS = 100
        private const val HELP_REPORT_MAX_ADDON_NAME = 120
        private const val HELP_REPORT_MAX_ADDRESS = 2048
        private const val HELP_REPORT_MAX_APP_VERSION = 40

        /** The website's largest list page; a list longer than [MAX_LIST_PAGES] of them is cut off. */
        private const val LIST_PAGE_SIZE = 500
        private const val MAX_LIST_PAGES = 20

        /** The website's largest catalog page, and how many of them a list row reads at most. */
        private const val LIST_ROW_PAGE_SIZE = 200
        private const val MAX_LIST_ROW_PAGES = 10

        /**
         * Every item of an offset-paged collection: [fetchPage] is asked for the page starting at
         * each skip in turn, until a short page, [maxPages] pages, or a page with nothing new.
         * The last guards against a server that predates `skip` and answers every request with
         * the first page: that page is kept once and the paging stops. Items are de-duplicated by
         * [key], first occurrence kept, so a list edited between two requests repeats nothing.
         */
        internal suspend fun <T> pageBySkip(
            pageSize: Int,
            maxPages: Int,
            key: (T) -> Any,
            fetchPage: suspend (skip: Int) -> List<T>
        ): List<T> {
            val seen = HashSet<Any>()
            val items = mutableListOf<T>()
            for (page in 0 until maxPages) {
                val batch = fetchPage(page * pageSize)
                var added = 0
                for (item in batch) {
                    if (seen.add(key(item))) {
                        items += item
                        added += 1
                    }
                }
                if (batch.size < pageSize || added == 0) break
            }
            return items
        }

        /** The furthest ahead the website's calendar looks. */
        const val MAX_CALENDAR_DAYS = 90

        private fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        /** The website keeps 500 characters of a sync error; this only bounds the request. */
        private const val MAX_REPORTED_ERROR_LENGTH = 2_000

        /** Routes that name the profile in the path; the PIN token still travels as a header. */
        internal fun profilePath(profileId: String, rest: String): String = "profiles/$profileId/$rest"

        /**
         * The API base a person typed, tidied: a scheme added when missing, trailing slashes
         * dropped. Null when it can't be a URL at all.
         *
         * Without a scheme, an address on the local network (see [isLocalNetworkHost]) gets
         * `http://`, since a server at home rarely has a certificate; anything else gets
         * `https://`, so a public address never sends the pairing code and tokens in the clear.
         * A scheme typed explicitly is kept as it is.
         */
        fun normalizeServerUrl(raw: String): String? = FetchServerAddress.normalize(raw)

        /** The host part of a scheme-less address: no user info, port, path or IPv6 brackets. */
        internal fun hostOf(address: String): String = FetchServerAddress.hostOf(address)

        /** See [FetchServerAddress.isLocalNetworkHost]. */
        internal fun isLocalNetworkHost(host: String): Boolean = FetchServerAddress.isLocalNetworkHost(host)

        internal fun endpoint(serverUrl: String, path: String): String = "${serverUrl.trimEnd('/')}/$path"
    }
}
