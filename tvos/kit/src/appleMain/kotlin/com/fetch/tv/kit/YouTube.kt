package com.fetch.tv.kit

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.website.device.DeviceFiles
import com.fetch.tv.data.website.device.DeviceProfile
import com.fetch.tv.data.website.device.DeviceSecrets
import com.fetch.tv.data.youtube.DeArrowApi
import com.fetch.tv.data.youtube.ReturnYouTubeDislikeApi
import com.fetch.tv.data.youtube.SponsorBlockApi
import com.fetch.tv.data.youtube.TrailerResult
import com.fetch.tv.data.youtube.YouTubeAccount
import com.fetch.tv.data.youtube.YouTubeApiClient
import com.fetch.tv.data.youtube.YouTubeAuthStorage
import com.fetch.tv.data.youtube.YouTubeBranding
import com.fetch.tv.data.youtube.YouTubeBrowseTarget
import com.fetch.tv.data.youtube.YouTubeCaptionTrack
import com.fetch.tv.data.youtube.YouTubeCaptions
import com.fetch.tv.data.youtube.YouTubeComment
import com.fetch.tv.data.youtube.YouTubeFeed
import com.fetch.tv.data.youtube.YouTubeFeedFilter
import com.fetch.tv.data.youtube.YouTubeInnerTube
import com.fetch.tv.data.youtube.YouTubeLikeStatus
import com.fetch.tv.data.youtube.YouTubeLink
import com.fetch.tv.data.youtube.YouTubeLinkKind
import com.fetch.tv.data.youtube.YouTubeLocale
import com.fetch.tv.data.youtube.YouTubePage
import com.fetch.tv.data.youtube.YouTubePlayerInfo
import com.fetch.tv.data.youtube.YouTubePlaylistPrivacy
import com.fetch.tv.data.youtube.YouTubeResume
import com.fetch.tv.data.youtube.YouTubeResumePoint
import com.fetch.tv.data.youtube.YouTubeStoredAuth
import com.fetch.tv.data.youtube.YouTubeToken
import com.fetch.tv.data.youtube.YouTubeTokenPollResult
import com.fetch.tv.data.youtube.YouTubeTrailers
import com.fetch.tv.data.youtube.YouTubeVideo
import com.fetch.tv.data.youtube.YouTubeVideoActions
import com.fetch.tv.data.youtube.YouTubeWatchSession
import com.fetch.tv.data.youtube.withBranding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// --- What Swift sees ---

/** A video on a YouTube shelf. [watchedPercent] is -1 when YouTube shows no progress for it. */
class YouTubeVideoSummary(
    val videoId: String,
    val title: String,
    val channelName: String?,
    /** "1.2M views · 3 days ago", as YouTube words it. */
    val detail: String?,
    val thumbnail: String,
    /** "4:13", or YouTube's "LIVE". */
    val duration: String?,
    val watchedPercent: Int,
    val isShort: Boolean,
    val isLive: Boolean,
    val channelId: String?,
    /** The playlist the card plays from, sent back when it plays so Up next continues the list. */
    val playlistId: String?,
    /** Where in [playlistId] it sits; -1 when YouTube doesn't say. */
    val playlistIndex: Int
)

/** A channel or playlist on a shelf; opens with [FetchKit.youTubeBrowse]. */
class YouTubeLinkSummary(
    val browseId: String,
    val params: String?,
    /** Null for Watch later and Liked videos, which the app names ([kind]). */
    val title: String?,
    val subtitle: String?,
    val thumbnail: String?,
    /** One of [YouTubeLinkKinds]. */
    val kind: String
)

object YouTubeLinkKinds {
    const val CHANNEL = "channel"
    const val PLAYLIST = "playlist"
    const val WATCH_LATER = "watch_later"
    const val LIKED = "liked"
}

/** A titled row of a YouTube page. [viewAllBrowseId] opens all of it, when YouTube links one. */
class YouTubeShelfSummary(
    val title: String?,
    val videos: List<YouTubeVideoSummary>,
    val links: List<YouTubeLinkSummary>,
    val isShorts: Boolean,
    val viewAllBrowseId: String?,
    val viewAllParams: String?
)

/** One page of a feed; [continuation] reads the next ([FetchKit.youTubeMore]), null on the last. */
class YouTubePageSummary(val shelves: List<YouTubeShelfSummary>, val continuation: String?)

/** The feeds of the YouTube tab, as the Android TV's ([YouTubeFeed]). */
object YouTubeFeeds {
    const val HOME = "home"
    const val SUBSCRIPTIONS = "subscriptions"
    const val HISTORY = "history"
    const val LIBRARY = "library"
    const val SEARCH = "search"

    internal fun of(key: String): YouTubeFeed = when (key) {
        SUBSCRIPTIONS -> YouTubeFeed.SUBSCRIPTIONS
        HISTORY -> YouTubeFeed.HISTORY
        LIBRARY -> YouTubeFeed.LIBRARY
        SEARCH -> YouTubeFeed.SEARCH
        else -> YouTubeFeed.HOME
    }
}

/** A sign-in to finish on a phone: enter [userCode] at [verificationUrl] (the QR opens it). */
class YouTubeSignInCode(val userCode: String, val verificationUrl: String, val expiresInSeconds: Int, val intervalSeconds: Int)

/** How a sign-in poll went: one of [YouTubeSignInStates], and the account's name once approved. */
class YouTubeSignInPoll(val state: String, val accountName: String?, val message: String?, val intervalSeconds: Int)

object YouTubeSignInStates {
    const val PENDING = "pending"
    const val APPROVED = "approved"
    const val EXPIRED = "expired"
    const val DENIED = "denied"
    const val FAILED = "failed"
}

/** A channel the signed-in Google account can act as: its own ([pageId] null) or a brand account. */
class YouTubeChannelSummary(val name: String, val handle: String?, val photo: String?, val pageId: String?, val selected: Boolean)

/** The open profile's YouTube settings and sign-in, for Settings › YouTube. */
class YouTubeSettingsSummary(
    val signedIn: Boolean,
    val accountName: String?,
    val sponsorBlock: Boolean,
    val watchHistory: Boolean,
    val showShorts: Boolean,
    val showLive: Boolean,
    val hideWatched: Boolean,
    val homeRow: Boolean,
    val autoplay: Boolean,
    val deArrow: Boolean,
    val returnDislike: Boolean,
    /** The tallest picture to play, one of [YouTubeVideoHeights.options]. */
    val maxVideoHeight: Int
)

/** The heights Settings › YouTube › Video quality offers, the Android TV's. */
object YouTubeVideoHeights {
    val options: List<Int> = listOf(720, 1080, 1440, 2160)

    /** No cap in practice: YouTube has nothing taller for Apple's player. The Android TV starts at 1080. */
    internal const val DEFAULT = 2160
}

/** The keys [FetchKit.setYouTubeSetting] takes. */
object YouTubeSettingKeys {
    const val SPONSOR_BLOCK = "sponsor_block"
    const val WATCH_HISTORY = "watch_history"
    const val SHOW_SHORTS = "show_shorts"
    const val SHOW_LIVE = "show_live"
    const val HIDE_WATCHED = "hide_watched"
    const val HOME_ROW = "home_row"
    const val AUTOPLAY = "autoplay"
    const val DEARROW = "dearrow"
    const val RETURN_DISLIKE = "return_dislike"
}

/** A part of the video SponsorBlock users marked, skipped as it plays. */
class YouTubeSegmentSummary(val startMs: Long, val endMs: Long, val category: String)

/**
 * How to play a video: [url] in Apple's player ([isHls]), from [startMs] (0 for the start),
 * skipping [segments]; [error] says why it can't play when [url] is null.
 */
class YouTubePlaybackSummary(
    val url: String?,
    val isHls: Boolean,
    val error: String?,
    val startMs: Long,
    val segments: List<YouTubeSegmentSummary>
)

/** A caption track a video has; [label] as the menu shows it (the app adds "(auto-generated)"). */
class YouTubeCaptionTrackSummary(
    val id: String,
    val languageCode: String,
    val name: String,
    val isAutoGenerated: Boolean,
    val isTranslated: Boolean
)

class YouTubeCaptionCueSummary(val startMs: Long, val endMs: Long, val text: String)

/**
 * What the player offers beside the video: its caption [tracks] in the menu's order, the one to
 * show at once ([defaultTrackId], null for none), and the signed-in channel's rating of it
 * ([likeStatus], one of [YouTubeRatings]; null when there's nothing to rate with, as signed out,
 * in YouTube Kids, or for a video with ratings off). [canSubscribe] is false where YouTube shows
 * no subscribe button, as on the channel's own videos. [next] is what plays after it (the
 * playlist's next video, or YouTube's pick) and [related] what else to offer, both as the
 * profile's feed settings filter them; none signed out or in YouTube Kids, whose own feed gives them.
 */
class YouTubeExtrasSummary(
    val tracks: List<YouTubeCaptionTrackSummary>,
    val defaultTrackId: String?,
    val likeStatus: String?,
    val canSubscribe: Boolean,
    val subscribed: Boolean,
    val channelName: String?,
    val next: YouTubeVideoSummary?,
    val related: List<YouTubeVideoSummary>,
    /** The playlist [next] continues, when it does. */
    val playlistTitle: String?
)

/** Like and dislike counts, as Return YouTube Dislike estimates them. */
class YouTubeVotesSummary(val likes: Long, val dislikes: Long)

/** One of the signed-in channel's playlists, in YouTube's "Save" list. */
class YouTubePlaylistOptionSummary(val id: String, val title: String, val containsVideo: Boolean)

/** Who can see a playlist [FetchKit.youTubeCreatePlaylist] makes. */
object YouTubePrivacies {
    const val PRIVATE = "private"
    const val UNLISTED = "unlisted"
    const val PUBLIC = "public"

    internal fun of(key: String): YouTubePlaylistPrivacy = when (key) {
        PUBLIC -> YouTubePlaylistPrivacy.PUBLIC
        UNLISTED -> YouTubePlaylistPrivacy.UNLISTED
        else -> YouTubePlaylistPrivacy.PRIVATE
    }
}

object YouTubeRatings {
    const val LIKE = "like"
    const val DISLIKE = "dislike"
    const val NONE = "none"

    internal fun of(status: YouTubeLikeStatus): String = when (status) {
        YouTubeLikeStatus.LIKE -> LIKE
        YouTubeLikeStatus.DISLIKE -> DISLIKE
        YouTubeLikeStatus.INDIFFERENT -> NONE
    }

    internal fun status(key: String): YouTubeLikeStatus = when (key) {
        LIKE -> YouTubeLikeStatus.LIKE
        DISLIKE -> YouTubeLikeStatus.DISLIKE
        else -> YouTubeLikeStatus.INDIFFERENT
    }
}

class YouTubeCommentSummary(
    val id: String,
    val author: String,
    val text: String,
    /** "6 years ago". */
    val published: String?,
    /** "4.8M"; null when there are none. */
    val likeCount: String?,
    val isPinned: Boolean,
    val isCreator: Boolean
)

/** A video's description and numbers, and its first comments; [continuation] reads more ([FetchKit.youTubeComments]). */
class YouTubeDetailsSummary(
    val title: String?,
    val description: String,
    val viewCount: String?,
    val published: String?,
    val channelName: String?,
    val subscriberCount: String?,
    val commentCount: String?,
    val comments: List<YouTubeCommentSummary>,
    val continuation: String?
)

class YouTubeCommentsPageSummary(val comments: List<YouTubeCommentSummary>, val continuation: String?)

/** The YouTube Kids home: its tabs (by name, opened with their [tabParams]) and the open tab's videos. */
class YouTubeKidsSummary(val tabs: List<String>, val tabParams: List<String>, val selectedTab: Int, val videos: List<YouTubeVideoSummary>)

// --- Kept on this Apple TV ---

/** A profile's YouTube sign-in, in the Keychain (as the trackers' are), with a pending sign-in's code. */
@Serializable
internal data class StoredYouTubeAuth(
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val accessTokenExpiresAt: Long? = null,
    val clientId: String? = null,
    val clientSecret: String? = null,
    val pageId: String? = null,
    val accountName: String? = null,
    val deviceCode: String? = null,
    val deviceClientId: String? = null,
    val deviceClientSecret: String? = null
) {
    val signedIn: Boolean get() = !refreshToken.isNullOrBlank()
}

/** A profile's YouTube settings and resume points (youtube.json), as the Android TV keeps them per profile. */
@Serializable
internal data class YouTubeProfileSettings(
    val sponsorBlock: Boolean = true,
    val watchHistory: Boolean = true,
    val showShorts: Boolean = true,
    val showLive: Boolean = true,
    val hideWatched: Boolean = false,
    // Off until turned on, as on the Android TV (DEFAULT_HOME_ROW_ENABLED).
    val homeRow: Boolean = false,
    // As the Android TV's defaults: Up next plays on, the two community services are asked for.
    val autoplay: Boolean = true,
    val deArrow: Boolean = false,
    val returnDislike: Boolean = false,
    val maxVideoHeight: Int = YouTubeVideoHeights.DEFAULT,
    // Captions start off, and once picked come back in that language, as on the Android TV.
    val captionsOn: Boolean = false,
    val captionLanguage: String? = null,
    val resume: List<YouTubeResumePoint> = emptyList()
) {
    val filter: YouTubeFeedFilter get() = YouTubeFeedFilter(showShorts, showLive, hideWatched)
}

/** The sign-ins of every profile, by slot, kept under one Keychain key each. */
internal class YouTubeAuthStore(private val secrets: DeviceSecrets) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun key(slot: Int) = "$KEY_PREFIX.$slot"

    fun load(slot: Int): StoredYouTubeAuth =
        secrets.read(key(slot))?.let { runCatching { json.decodeFromString(StoredYouTubeAuth.serializer(), it) }.getOrNull() }
            ?: StoredYouTubeAuth()

    fun save(slot: Int, auth: StoredYouTubeAuth?) {
        val empty = auth == null || (auth.refreshToken == null && auth.deviceCode == null)
        secrets.write(key(slot), if (empty) null else json.encodeToString(StoredYouTubeAuth.serializer(), auth!!))
    }

    /** [change] applied only while [slot] still holds the sign-in [from] was read from. */
    fun updateIf(slot: Int, from: YouTubeStoredAuth, change: (StoredYouTubeAuth) -> StoredYouTubeAuth?) {
        val current = load(slot)
        if (current.refreshToken != from.refreshToken) return
        save(slot, change(current))
    }

    companion object {
        const val KEY_PREFIX = "youtube.auth"
    }
}

/** [YouTubeAuthStorage] over [store], for the profile [slot] gives at the time of each read. */
internal class KitYouTubeAuthStorage(private val store: YouTubeAuthStore, private val slot: () -> Int) : YouTubeAuthStorage {
    override suspend fun read(): YouTubeStoredAuth {
        val at = slot()
        val auth = store.load(at)
        return YouTubeStoredAuth(at, auth.accessToken, auth.refreshToken, auth.accessTokenExpiresAt, auth.clientId, auth.clientSecret, auth.pageId)
    }

    override suspend fun saveRefreshedToken(from: YouTubeStoredAuth, token: YouTubeToken, nowMs: Long) {
        val at = from.location as? Int ?: return
        store.updateIf(at, from) {
            it.copy(
                accessToken = token.accessToken,
                refreshToken = token.refreshToken?.takeIf { new -> new.isNotBlank() } ?: it.refreshToken,
                accessTokenExpiresAt = nowMs + token.expiresInSeconds * 1000L
            )
        }
    }

    override suspend fun expireAccessToken(from: YouTubeStoredAuth) {
        val at = from.location as? Int ?: return
        store.updateIf(at, from) { it.copy(accessTokenExpiresAt = 0L) }
    }

    override suspend fun clearRevokedSignIn(from: YouTubeStoredAuth) {
        val at = from.location as? Int ?: return
        store.updateIf(at, from) { null }
    }
}

/** The shared client, with the device-code sign-in's steps the kit drives. */
internal class KitYouTubeClient(http: HttpTransport, storage: YouTubeAuthStorage, locale: () -> YouTubeLocale, now: () -> Long) :
    YouTubeApiClient(http, storage, locale, now) {
    suspend fun poll(deviceCode: String, clientId: String, clientSecret: String): TokenPoll = exchangeDeviceCode(deviceCode, clientId, clientSecret)
    suspend fun account(accessToken: String?, pageId: String?): YouTubeAccount? = fetchAccount(accessToken, pageId)
    suspend fun forget(refreshToken: String) = revoke(refreshToken)
    suspend fun accountNow(): Pair<YouTubeStoredAuth, YouTubeAccount>? = currentAccount()
}

// --- The kit's part ---

/**
 * YouTube on the Apple TV, as the Android TV has it: the TV client's device-code sign-in (the
 * sign-in per profile in the Keychain), the signed-in feeds, search, channel and playlist pages,
 * YouTube Kids for a kids profile whose parent turned it on, SponsorBlock, Fetch's own resume
 * points and YouTube's watch history. Videos play through the trailer path's stream finding.
 */
internal class YouTubeKit(
    http: HttpTransport,
    secrets: DeviceSecrets,
    private val files: DeviceFiles,
    private val scope: CoroutineScope,
    private val slot: () -> Int,
    private val now: () -> Long,
    locale: () -> YouTubeLocale
) {
    private val http = http
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val auth = YouTubeAuthStore(secrets)
    val client = KitYouTubeClient(http, KitYouTubeAuthStorage(auth, slot), locale, now)
    private val streams = YouTubeTrailers(http, now = now)
    // Touched on the main thread only, where the kit runs its work.
    private val sessions = HashMap<String, YouTubeWatchSession>()
    // The player response asked for once per playback: history, captions. Main thread only.
    private val playerInfos = LinkedHashMap<String, Deferred<YouTubePlayerInfo?>>()
    private val captionTracks = LinkedHashMap<String, List<YouTubeCaptionTrack>>()
    // The subscribe button's params and state for the latest videos, by video. Main thread only.
    private val videoActions = LinkedHashMap<String, YouTubeVideoActions>()
    // DeArrow's answers, a video without any as null, so none is asked twice. Main thread only.
    private val brandings = LinkedHashMap<String, YouTubeBranding?>()

    private fun settingsPath(at: Int = slot()) = DeviceProfile.folderOf(at) + SETTINGS_FILE

    fun settings(at: Int = slot()): YouTubeProfileSettings =
        files.read(settingsPath(at))?.let { runCatching { json.decodeFromString(YouTubeProfileSettings.serializer(), it) }.getOrNull() }
            ?: YouTubeProfileSettings()

    fun saveSettings(settings: YouTubeProfileSettings, at: Int = slot()) {
        files.write(settingsPath(at), json.encodeToString(YouTubeProfileSettings.serializer(), settings))
    }

    fun summary(): YouTubeSettingsSummary {
        val s = settings()
        val a = auth.load(slot())
        return YouTubeSettingsSummary(
            a.signedIn, a.accountName, s.sponsorBlock, s.watchHistory, s.showShorts, s.showLive, s.hideWatched, s.homeRow,
            s.autoplay, s.deArrow, s.returnDislike,
            s.maxVideoHeight.takeIf { it in YouTubeVideoHeights.options } ?: YouTubeVideoHeights.DEFAULT
        )
    }

    fun setMaxVideoHeight(height: Int) {
        if (height in YouTubeVideoHeights.options) saveSettings(settings().copy(maxVideoHeight = height))
    }

    fun set(key: String, on: Boolean) {
        val s = settings()
        saveSettings(
            when (key) {
                YouTubeSettingKeys.SPONSOR_BLOCK -> s.copy(sponsorBlock = on)
                YouTubeSettingKeys.WATCH_HISTORY -> s.copy(watchHistory = on)
                YouTubeSettingKeys.SHOW_SHORTS -> s.copy(showShorts = on)
                YouTubeSettingKeys.SHOW_LIVE -> s.copy(showLive = on)
                YouTubeSettingKeys.HIDE_WATCHED -> s.copy(hideWatched = on)
                YouTubeSettingKeys.HOME_ROW -> s.copy(homeRow = on)
                YouTubeSettingKeys.AUTOPLAY -> s.copy(autoplay = on)
                YouTubeSettingKeys.DEARROW -> s.copy(deArrow = on)
                YouTubeSettingKeys.RETURN_DISLIKE -> s.copy(returnDislike = on)
                else -> error("Unknown YouTube setting $key")
            }
        )
    }

    // --- Sign-in ---

    suspend fun startSignIn(): YouTubeSignInCode {
        val at = slot()
        val code = client.requestDeviceCode()
        auth.save(at, auth.load(at).copy(deviceCode = code.deviceCode, deviceClientId = code.clientId, deviceClientSecret = code.clientSecret))
        return YouTubeSignInCode(code.userCode, code.verificationUrl, code.expiresInSeconds, code.intervalSeconds)
    }

    suspend fun pollSignIn(): YouTubeSignInPoll {
        val at = slot()
        val pending = auth.load(at)
        val deviceCode = pending.deviceCode ?: return YouTubeSignInPoll(YouTubeSignInStates.EXPIRED, null, null, 0)
        val clientId = pending.deviceClientId ?: YouTubeInnerTube.CLIENT_ID
        val clientSecret = pending.deviceClientSecret ?: YouTubeInnerTube.CLIENT_SECRET
        val result = try {
            client.poll(deviceCode, clientId, clientSecret)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return YouTubeSignInPoll(YouTubeSignInStates.FAILED, null, e.message ?: "Network error", 0)
        }
        return when (result) {
            is YouTubeApiClient.TokenPoll.Token -> {
                val token = result.token
                auth.save(
                    at,
                    StoredYouTubeAuth(
                        accessToken = token.accessToken,
                        refreshToken = token.refreshToken,
                        accessTokenExpiresAt = now() + token.expiresInSeconds * 1000L,
                        clientId = clientId,
                        clientSecret = clientSecret
                    )
                )
                val account = try {
                    client.account(token.accessToken, null)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                // Only onto this sign-in: a sign-out meanwhile stays as it is.
                val saved = auth.load(at)
                if (account != null && saved.refreshToken == token.refreshToken) {
                    auth.save(at, saved.copy(accountName = account.name ?: account.handle))
                }
                YouTubeSignInPoll(YouTubeSignInStates.APPROVED, account?.name, null, 0)
            }
            is YouTubeApiClient.TokenPoll.Status -> when (val status = result.status) {
                YouTubeTokenPollResult.Pending -> YouTubeSignInPoll(YouTubeSignInStates.PENDING, null, null, 0)
                is YouTubeTokenPollResult.SlowDown -> YouTubeSignInPoll(YouTubeSignInStates.PENDING, null, null, status.intervalSeconds)
                YouTubeTokenPollResult.Expired -> {
                    cancelSignIn()
                    YouTubeSignInPoll(YouTubeSignInStates.EXPIRED, null, null, 0)
                }
                YouTubeTokenPollResult.Denied -> {
                    cancelSignIn()
                    YouTubeSignInPoll(YouTubeSignInStates.DENIED, null, null, 0)
                }
                is YouTubeTokenPollResult.Approved -> YouTubeSignInPoll(YouTubeSignInStates.APPROVED, status.accountName, null, 0)
                is YouTubeTokenPollResult.Failed -> YouTubeSignInPoll(YouTubeSignInStates.FAILED, null, status.reason, 0)
            }
        }
    }

    fun cancelSignIn() {
        val at = slot()
        auth.save(at, auth.load(at).copy(deviceCode = null, deviceClientId = null, deviceClientSecret = null))
    }

    /** Signs the profile out here at once, then tells Google to drop the sign-in. */
    fun signOut() {
        val at = slot()
        val token = auth.load(at).refreshToken
        auth.save(at, null)
        sessions.clear()
        if (!token.isNullOrBlank()) scope.launch { runCatching { client.forget(token) } }
    }

    suspend fun channels(): List<YouTubeChannelSummary> {
        val selected = auth.load(slot()).pageId
        return client.listAccounts().map {
            YouTubeChannelSummary(it.name ?: it.handle.orEmpty(), it.handle, it.photoUrl, it.pageId, it.pageId == selected)
        }
    }

    /** Acts as the channel [pageId] (null for the account's own) from now on, as the Android TV's channel pick. */
    fun selectChannel(pageId: String?, name: String) {
        val at = slot()
        val current = auth.load(at)
        if (!current.signedIn) return
        auth.save(at, current.copy(pageId = pageId, accountName = name))
    }

    // --- Pages ---

    suspend fun feed(key: String, query: String?): YouTubePageSummary {
        val feed = YouTubeFeeds.of(key)
        if (feed != YouTubeFeed.SEARCH) requireSignedIn()
        return settings().filter.apply(client.loadFeed(feed, query), feed).branded().toSummary()
    }

    suspend fun more(key: String, token: String): YouTubePageSummary {
        val feed = YouTubeFeeds.of(key)
        return settings().filter.apply(client.loadMore(feed, token), feed).branded().toSummary()
    }

    suspend fun browse(browseId: String, params: String?): YouTubePageSummary =
        settings().filter.apply(client.loadBrowse(YouTubeBrowseTarget(browseId, params)), YouTubeFeed.HOME).branded().toSummary()

    /**
     * The newest videos of the profile's subscriptions, for Home's "YouTube subscriptions" row, as
     * the Android TV's; none when the row is off or the profile is signed out.
     */
    suspend fun homeRow(): List<YouTubeVideoSummary> {
        if (!settings().homeRow || !auth.load(slot()).signedIn) return emptyList()
        val page = settings().filter.apply(client.loadFeed(YouTubeFeed.SUBSCRIPTIONS), YouTubeFeed.SUBSCRIPTIONS)
        return branded(page.shelves.flatMap { it.videos }.take(HOME_ROW_SIZE)).map { it.toSummary() }
    }

    /**
     * With DeArrow on, [videos] with its community titles and thumbnails. The page waits for them
     * [BRANDING_WAIT_MS] at most: a video whose answer is late keeps YouTube's own.
     */
    suspend fun branded(videos: List<YouTubeVideo>): List<YouTubeVideo> {
        if (!settings().deArrow || videos.isEmpty()) return videos
        val asked = videos.map { it.videoId }.distinct().filter { it !in brandings }
        if (asked.isNotEmpty()) {
            withTimeoutOrNull(BRANDING_WAIT_MS) {
                val limit = Semaphore(BRANDING_PARALLEL)
                coroutineScope {
                    asked.forEach { id ->
                        launch {
                            try {
                                val found = limit.withPermit { DeArrowApi.branding(http, id) }
                                brandings[id] = found
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // Not kept, so the video is asked again next time.
                            }
                        }
                    }
                }
            }
        }
        val branded = videos.map { it.withBranding(brandings[it.videoId]) }
        while (brandings.size > BRANDINGS_KEPT) brandings.remove(brandings.keys.first())
        return branded
    }

    private suspend fun YouTubePage.branded(): YouTubePage {
        if (!settings().deArrow) return this
        val byId = branded(shelves.flatMap { it.videos }).associateBy { it.videoId }
        return copy(shelves = shelves.map { shelf ->
            shelf.copy(videos = shelf.videos.map { video ->
                val branded = byId[video.videoId] ?: return@map video
                video.copy(title = branded.title, thumbnailUrl = branded.thumbnailUrl)
            })
        })
    }

    suspend fun kidsHome(): YouTubeKidsSummary {
        val home = client.loadKidsHome()
        return YouTubeKidsSummary(home.tabs.map { it.title }, home.tabs.map { it.params }, home.selectedTab ?: -1, home.videos.map { it.toSummary() })
    }

    suspend fun kidsTab(params: String): List<YouTubeVideoSummary> = client.loadKidsTab(params).map { it.toSummary() }

    private fun requireSignedIn() {
        if (!auth.load(slot()).signedIn) error(SIGNED_OUT)
    }

    // --- Playback ---

    /**
     * How to play [videoId]: its stream as trailers find it, where to start (this profile's saved
     * place unless YouTube's progress, [watchedPercent], is clearly further), and the SponsorBlock
     * segments to skip when that is on. While signed in with Watch history on, YouTube is told
     * about the playback ([report]) so it shows in the account's history.
     */
    suspend fun play(videoId: String, watchedPercent: Int, durationLabel: String?, language: String, region: String, kids: Boolean): YouTubePlaybackSummary {
        val settings = settings()
        val stream = streams.resolve(videoId, language.ifBlank { "en" }, region.ifBlank { "US" })
        if (stream is TrailerResult.Failed) return YouTubePlaybackSummary(null, false, stream.reason.message, 0, emptyList())
        stream as TrailerResult.Playable
        val saved = settings.resume.firstOrNull { it.videoId == videoId }
        val durationMs = saved?.durationMs?.takeIf { it > 0 } ?: YouTubeResume.durationLabelMs(durationLabel) ?: 0L
        val percent = watchedPercent.takeIf { it >= 0 }
        val start = YouTubeResume.startPositionMs(saved?.positionMs, percent, durationMs) ?: 0L
        val segments = if (settings.sponsorBlock) SponsorBlockApi.segments(http, videoId) else emptyList()
        // History goes only to a signed-in account, never from YouTube Kids.
        val info = playerInfo(videoId, kids, fresh = true)
        if (!kids && settings.watchHistory && auth.load(slot()).signedIn) {
            scope.launch {
                runCatching { client.newWatchSession(videoId, info.await(), start / 1000f)?.let { sessions[videoId] = it } }
            }
        }
        return YouTubePlaybackSummary(
            stream.url,
            stream.isHls,
            null,
            start,
            segments.map { YouTubeSegmentSummary(it.startMs, it.endMs, it.category) }
        )
    }

    /** Where [videoId] got to: saved as this profile's resume point, and reported to YouTube's history. */
    fun report(videoId: String, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0L) return
        val at = slot()
        val settings = settings(at)
        saveSettings(settings.copy(resume = YouTubeResume.updatePoints(settings.resume, videoId, positionMs, durationMs, now())), at)
        val session = sessions[videoId] ?: return
        scope.launch { client.reportWatchTime(session, positionMs / 1000f, durationMs / 1000f) }
    }

    /** The signed-in TV player's answer for [videoId], asked once per playback ([fresh] asks again). */
    private fun playerInfo(videoId: String, kids: Boolean, fresh: Boolean = false): Deferred<YouTubePlayerInfo?> {
        val key = if (kids) "kids:$videoId" else videoId
        if (!fresh) playerInfos[key]?.let { return it }
        // Only a signed-in profile can ask, and never for YouTube Kids: a kids profile may still
        // hold a sign-in from before its rules, and Kids must never carry that account.
        val signedIn = !kids && auth.load(slot()).signedIn
        val info = scope.async { if (signedIn) runCatching { client.loadPlayerInfo(videoId) }.getOrNull() else null }
        playerInfos[key] = info
        // Only the latest few: a long session watches many videos.
        if (playerInfos.size > PLAYER_INFO_KEPT) playerInfos.remove(playerInfos.keys.first { it != key })
        return info
    }

    // --- Beside the video: captions, rating, description and comments ---

    /**
     * [videoId]'s caption tracks (translations offered into the last caption language picked
     * here and the profile's subtitle languages, [subtitleLanguages]), the one to show while
     * captions are on, the signed-in channel's rating and subscription, and what plays next, as
     * the Android TV's player has them. From a playlist ([playlistId], [playlistIndex]), next is
     * the list's next video.
     */
    suspend fun extras(
        videoId: String,
        kids: Boolean,
        subtitleLanguages: List<String>,
        playlistId: String? = null,
        playlistIndex: Int? = null
    ): YouTubeExtrasSummary = coroutineScope {
        val settings = settings()
        val signedIn = auth.load(slot()).signedIn
        // Not part of YouTube Kids, and only a signed-in channel can rate or subscribe.
        val watchNext = if (kids || !signedIn) null else async {
            try {
                val found = settings.filter.apply(client.loadWatchNext(videoId, playlistId, playlistIndex))
                val branded = branded(listOfNotNull(found.next) + found.related)
                if (found.next == null) found.copy(related = branded) else found.copy(next = branded.first(), related = branded.drop(1))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        val languages = listOfNotNull(settings.captionLanguage) + subtitleLanguages
        // The signed-in answer's, else asked signed out (signed out, YouTube Kids, or it failed).
        val captions = playerInfo(videoId, kids).await()?.captions ?: client.loadSignedOutCaptions(videoId)
        val tracks = YouTubeCaptions.tracks(listOf(captions), translateInto = languages.distinct())
        captionTracks[videoId] = tracks
        if (captionTracks.size > PLAYER_INFO_KEPT) captionTracks.remove(captionTracks.keys.first { it != videoId })
        val next = watchNext?.await()
        val actions = next?.actions
        if (actions != null) videoActions[videoId] = actions
        if (videoActions.size > PLAYER_INFO_KEPT) videoActions.remove(videoActions.keys.first { it != videoId })
        val default = if (settings.captionsOn) YouTubeCaptions.pickDefault(tracks, languages) else null
        YouTubeExtrasSummary(
            YouTubeCaptions.menuOrder(tracks).map { YouTubeCaptionTrackSummary(it.id, it.languageCode, it.name, it.isAutoGenerated, it.isTranslated) },
            default?.id,
            actions?.likeStatus?.let(YouTubeRatings::of),
            canSubscribe = actions?.subscribed != null && actions.channelId != null,
            subscribed = actions?.subscribed == true,
            channelName = actions?.channelName,
            next = next?.next?.toSummary(),
            related = next?.related.orEmpty().filter { it.videoId != next?.next?.videoId }.take(RELATED_SHOWN).map { it.toSummary() },
            playlistTitle = next?.playlist?.let { list -> list.title.takeIf { list.playlistId == next.next?.playlistId } }
        )
    }

    /** Subscribes the signed-in channel to [videoId]'s ([extras] asked about it first), or unsubscribes; fails when YouTube refuses. */
    suspend fun subscribe(videoId: String, subscribed: Boolean) {
        requireSignedIn()
        val actions = videoActions[videoId] ?: error(ACTION_FAILED)
        val channelId = actions.channelId ?: error(ACTION_FAILED)
        refusedAsText { client.setSubscribed(channelId, subscribed, if (subscribed) actions.subscribeParams else actions.unsubscribeParams) }
    }

    /** YouTube's "Save" list for [videoId]: the channel's playlists, Watch later first. */
    suspend fun playlists(videoId: String): List<YouTubePlaylistOptionSummary> {
        requireSignedIn()
        return try {
            client.loadPlaylistOptions(videoId).map { YouTubePlaylistOptionSummary(it.playlistId, it.title, it.containsVideo) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error(PLAYLISTS_FAILED)
        }
    }

    /** Adds [videoId] to [playlistId], or takes it out; fails when YouTube refuses. */
    suspend fun setInPlaylist(playlistId: String, videoId: String, inPlaylist: Boolean) {
        requireSignedIn()
        refusedAsText { client.setInPlaylist(playlistId, videoId, inPlaylist) }
    }

    /** Makes a playlist named [title] holding [videoId]; [privacy] is one of [YouTubePrivacies]. */
    suspend fun createPlaylist(title: String, videoId: String, privacy: String) {
        requireSignedIn()
        val name = title.trim().ifEmpty { error(ACTION_FAILED) }
        refusedAsText { client.createPlaylist(name, videoId, YouTubePrivacies.of(privacy)) }
    }

    /** [videoId]'s like and dislike counts; null while they're off, or when there are none. */
    suspend fun votes(videoId: String): YouTubeVotesSummary? {
        if (!settings().returnDislike) return null
        return ReturnYouTubeDislikeApi.votes(http, videoId)?.let { YouTubeVotesSummary(it.likes, it.dislikes) }
    }

    private suspend fun refusedAsText(send: suspend () -> Unit) {
        try {
            send()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error(ACTION_FAILED)
        }
    }

    /**
     * The cues of [videoId]'s caption track [trackId] (from [extras]); remembers the pick, or that
     * captions are off ([trackId] null), for the next video. Fails when none of its links answer.
     */
    suspend fun captions(videoId: String, trackId: String?): List<YouTubeCaptionCueSummary> {
        val track = trackId?.let { id -> captionTracks[videoId]?.firstOrNull { it.id == id } }
        val at = slot()
        val settings = settings(at)
        // Off keeps the language, so captions come back in it.
        saveSettings(settings.copy(captionsOn = track != null, captionLanguage = track?.languageCode ?: settings.captionLanguage), at)
        if (track == null) return emptyList()
        val cues = YouTubeCaptions.loadCues(track) { url ->
            withTimeoutOrNull(CAPTION_TIMEOUT_MS) {
                runCatching { http.execute(HttpRequest.get(url)) }.getOrNull()?.takeIf { it.isSuccessful }?.body
            }
        }
        if (cues.isEmpty()) error(CAPTIONS_FAILED)
        return cues.map { YouTubeCaptionCueSummary(it.startMs, it.endMs, it.text) }
    }

    /** Rates [videoId] as the signed-in channel ([status] one of [YouTubeRatings]); fails when YouTube refuses. */
    suspend fun rate(videoId: String, status: String) {
        requireSignedIn()
        try {
            client.setLikeStatus(videoId, YouTubeRatings.status(status))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error(ACTION_FAILED)
        }
    }

    suspend fun details(videoId: String): YouTubeDetailsSummary {
        val details = client.loadVideoDetails(videoId) ?: error(DETAILS_FAILED)
        return YouTubeDetailsSummary(
            details.title,
            details.description,
            details.viewCount,
            details.published,
            details.channelName,
            details.subscriberCount,
            details.commentCount,
            details.comments.map { it.toSummary() },
            details.commentsContinuation
        )
    }

    suspend fun comments(token: String): YouTubeCommentsPageSummary {
        val page = client.loadComments(token) ?: error(COMMENTS_FAILED)
        return YouTubeCommentsPageSummary(page.comments.map { it.toSummary() }, page.continuation)
    }

    private fun YouTubeComment.toSummary() = YouTubeCommentSummary(id, author, text, published, likeCount, isPinned, isCreator)

    private fun YouTubePage.toSummary() = YouTubePageSummary(
        shelves.map { shelf ->
            YouTubeShelfSummary(
                shelf.title,
                shelf.videos.map { it.toSummary() },
                shelf.links.map { it.toSummary() },
                shelf.isShorts,
                shelf.viewAll?.browseId,
                shelf.viewAll?.params
            )
        },
        continuation
    )

    companion object {
        const val SETTINGS_FILE = "youtube.json"
        const val HOME_ROW_SIZE = 20
        const val SIGNED_OUT = "Sign in to YouTube in Settings › YouTube"
        const val PLAYER_INFO_KEPT = 4
        const val CAPTION_TIMEOUT_MS = 15_000L
        const val RELATED_SHOWN = 8
        const val BRANDING_WAIT_MS = 3_000L
        const val BRANDING_PARALLEL = 6
        const val BRANDINGS_KEPT = 500
        // The Android TV's wording.
        const val CAPTIONS_FAILED = "These captions couldn’t be loaded. Try another track."
        const val ACTION_FAILED = "YouTube didn’t accept that. Try again."
        const val PLAYLISTS_FAILED = "Couldn’t load your playlists. Try again later."
        const val DETAILS_FAILED = "Couldn't load the description"
        const val COMMENTS_FAILED = "No comments"
    }
}

internal fun YouTubeVideo.toSummary() = YouTubeVideoSummary(
    videoId, title, channelName, detail, thumbnailUrl, duration, watchedPercent ?: -1, isShort, isLive, channelId,
    playlistId, playlistIndex ?: -1
)

internal fun YouTubeLink.toSummary() = YouTubeLinkSummary(
    target.browseId,
    target.params,
    title ?: target.title,
    subtitle,
    thumbnailUrl,
    when (kind) {
        YouTubeLinkKind.CHANNEL -> YouTubeLinkKinds.CHANNEL
        YouTubeLinkKind.PLAYLIST -> YouTubeLinkKinds.PLAYLIST
        YouTubeLinkKind.WATCH_LATER -> YouTubeLinkKinds.WATCH_LATER
        YouTubeLinkKind.LIKED -> YouTubeLinkKinds.LIKED
    }
)

