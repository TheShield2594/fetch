package com.fetch.tv.data.backup

import com.fetch.tv.core.parental.CertificationLevel
import com.fetch.tv.data.history.FinishedTitle
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.website.device.DeviceAddon
import com.fetch.tv.data.website.device.DeviceProfile
import com.fetch.tv.domain.model.WatchProgress
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * One profile in a whole-TV backup, as the Apple TV writes and reads it (#1631).
 *
 * [settings] is the synced settings' `features` object, the same blob the Android TV and the
 * website keep. [progress] is the desktop's progress file, which the Apple TV keeps; a backup
 * carries it in the Android TV's shape ([TvBackupFormat.toTvProgress], [TvBackupFormat.toTvWatched]).
 * [addons] is null when the backup has none for this profile.
 */
data class BackupProfile(
    val name: String,
    val isPrimary: Boolean,
    val avatarColorHex: String? = null,
    val avatarId: String? = null,
    /** The profile had a PIN where the backup was made, and was let in because it was given. */
    val hadPin: Boolean = false,
    /** Null when the backup doesn't say (the main profile, or an older file). */
    val usesPrimaryAddons: Boolean? = null,
    val settings: JsonObject? = null,
    val progress: ProgressFile = ProgressFile(),
    val addons: List<DeviceAddon>? = null,
    /** Age limits and kids rules, as the Android TV writes them; carried, never applied here. */
    val parental: JsonObject? = null,
    /** The library as the Android TV writes it. The desktop keeps one too; the Apple TV's is its website's, so it writes none. */
    val library: JsonArray = JsonArray(emptyList())
)

/** What [TvBackupFormat.read] found in a backup. */
data class BackupContents(
    val profiles: List<BackupProfile>,
    /** Entries that couldn't be read at all, so have no name to show. */
    val unreadable: Int,
    val includesAddons: Boolean
)

/**
 * The Android TV's whole-TV backup file (`fetch-backup`, its `TvBackup` and `ProfileTransfer`),
 * for the Apple TV and the desktop, so a backup made on one restores on the others (#1631).
 *
 * The file is the Android TV's version 2: one `fetch-profile` document per profile, with
 * `primary`, `hadPin`, `usesPrimaryAddons` and (when asked for) `addons` beside it. What each
 * carries that the other can't keep is left alone on reading: the Android TV's library, local
 * lists, collections, Home row order and parental limits mean nothing on an Apple TV, whose
 * watchlist, collections, Home layout and limits are its Fetch website's; an Apple TV writes
 * none of them but the profile's limits, so an Android TV restoring it still gets a kids
 * profile's limits. Watch progress and watched marks go both ways, as do settings and addons.
 */
object TvBackupFormat {
    const val FORMAT = "fetch-backup"
    const val VERSION = 2
    const val PROFILE_FORMAT = "fetch-profile"
    const val PROFILE_VERSION = 2

    /** The Android TV's limit on a profile's name. */
    const val MAX_NAME_LENGTH = 20

    /** As the desktop's [com.fetch.tv.data.history.WatchHistory] keeps them. */
    private const val MAX_FINISHED = 30

    const val NOT_A_BACKUP = "That file isn’t a Fetch backup. A single profile file goes under Move a profile."
    const val TOO_NEW = "That backup is from a newer version of Fetch. Update this TV first."
    const val NO_PROFILES = "That backup has no profiles in it."

    fun isBackup(document: JsonObject): Boolean = document.text("format") == FORMAT

    // --- Writing ---

    /** The whole backup: [profiles] in order, and the names of those [leftOut] for want of a PIN. */
    fun write(profiles: List<BackupProfile>, includeAddons: Boolean, leftOut: List<String>, now: Long): JsonObject =
        buildJsonObject {
            put("format", FORMAT)
            put("version", VERSION)
            put("exportedAt", now)
            put("includesAddons", includeAddons)
            put("profiles", JsonArray(profiles.map { profileDocument(it, includeAddons, now) }))
            put("leftOut", buildJsonArray { leftOut.forEach { add(JsonPrimitive(it)) } })
        }

    /** One profile as the Android TV's `ProfileTransfer.export` writes it, with the backup's keys beside it. */
    fun profileDocument(profile: BackupProfile, includeAddons: Boolean, now: Long): JsonObject = buildJsonObject {
        put("format", PROFILE_FORMAT)
        put("version", PROFILE_VERSION)
        put("exportedAt", now)
        put("profile", buildJsonObject {
            put("name", profile.name.trim().take(MAX_NAME_LENGTH))
            put("avatarColorHex", profile.avatarColorHex?.takeIf { COLOR_HEX.matches(it) } ?: DEFAULT_COLOR)
            profile.avatarId?.let { put("avatarId", it) }
        })
        put("settings", profile.settings ?: JsonObject(emptyMap()))
        put("library", profile.library)
        put("watched", toTvWatched(profile.progress, now))
        put("progress", toTvProgress(profile.progress))
        profile.parental?.let { put("parental", it) }
        put("primary", profile.isPrimary)
        if (profile.hadPin) put("hadPin", true)
        if (!profile.isPrimary) put("usesPrimaryAddons", profile.usesPrimaryAddons == true)
        // A profile on the main profile's addons has none of its own.
        val addons = profile.addons
        if (includeAddons && addons != null && (profile.isPrimary || profile.usesPrimaryAddons != true)) {
            put("addons", encodeAddons(addons))
        }
    }

    /**
     * Continue Watching as the Android TV keeps it: one entry per movie, or per episode of a show
     * (`<id>_s<season>e<episode>`). Next Up cards, hidden titles and resume points read from
     * Trakt, Simkl or MDBList are left out: the TV works out Next Up from watched marks, and a
     * tracker's points come back from the tracker.
     */
    fun toTvProgress(file: ProgressFile): JsonObject {
        val entries = file.entries.filter { !it.upNext && !it.hidden && it.source == null && it.durationMs > 0 && it.positionMs > 0 }
        return JsonObject(entries.associate { entry -> tvKey(entry.contentId, entry.season, entry.episode) to tvProgressEntry(entry) })
    }

    private fun tvProgressEntry(entry: ProgressEntry): JsonObject = buildJsonObject {
        put("contentId", entry.contentId)
        put("contentType", entry.contentType)
        put("name", entry.name)
        entry.poster?.let { put("poster", it) }
        entry.backdrop?.let { put("backdrop", it) }
        entry.logo?.let { put("logo", it) }
        put("videoId", entry.videoId)
        entry.season?.let { put("season", it) }
        entry.episode?.let { put("episode", it) }
        entry.episodeTitle?.let { put("episodeTitle", it) }
        put("position", entry.positionMs)
        put("duration", entry.durationMs)
        put("lastWatched", entry.lastWatched)
        put("source", WatchProgress.SOURCE_LOCAL)
    }

    /**
     * The watched marks, as the Android TV's watched items: one per movie, or per episode. A mark
     * is named by the title the progress file knows it by; one whose title isn't known is left
     * out unless its id is an IMDb one, read as `tt…:<season>:<episode>` for an episode. When it
     * was watched is the title's finish time when known, else [now].
     */
    fun toTvWatched(file: ProgressFile, now: Long): JsonArray {
        val titles = knownTitles(file)
        val finishedAt = file.finished.associate { it.contentId to it.at }
        return JsonArray(
            file.watched.distinct().mapNotNull { videoId ->
                val mark = parseVideoId(videoId, titles.keys) ?: return@mapNotNull null
                val known = titles[mark.contentId]
                val type = known?.type ?: if (mark.season != null) "series" else "movie"
                buildJsonObject {
                    put("contentId", mark.contentId)
                    put("contentType", type)
                    put("title", known?.name?.takeIf { it.isNotBlank() } ?: mark.contentId)
                    mark.season?.let { put("season", it) }
                    mark.episode?.let { put("episode", it) }
                    put("watchedAt", finishedAt[mark.contentId] ?: now)
                    known?.poster?.let { put("poster", it) }
                }
            }
        )
    }

    // --- Reading ---

    /** Reads [document], failing with the message to show when it isn't a backup this app can restore. */
    fun read(document: JsonObject): BackupContents {
        require(isBackup(document)) { NOT_A_BACKUP }
        val version = (document["version"] as? JsonPrimitive)?.intOrNull ?: 0
        require(version in 1..VERSION) { TOO_NEW }
        val entries = (document["profiles"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        require(entries.isNotEmpty()) { NO_PROFILES }
        var unreadable = 0
        val profiles = entries.mapNotNull { entry ->
            readProfile(entry).also { if (it == null) unreadable++ }
        }
        return BackupContents(
            profiles = profiles,
            unreadable = unreadable,
            includesAddons = (document["includesAddons"] as? JsonPrimitive)?.booleanOrNull == true
        )
    }

    /** One profile document; null when it isn't one this app can read. */
    fun readProfile(document: JsonObject): BackupProfile? {
        if (document.text("format") != PROFILE_FORMAT) return null
        val version = (document["version"] as? JsonPrimitive)?.intOrNull ?: 0
        if (version !in 1..PROFILE_VERSION) return null
        val details = document["profile"] as? JsonObject ?: return null
        val name = details.text("name")?.trim()?.take(MAX_NAME_LENGTH).orEmpty()
        return BackupProfile(
            name = name,
            isPrimary = document.flag("primary") == true,
            avatarColorHex = details.text("avatarColorHex")?.takeIf { COLOR_HEX.matches(it) },
            avatarId = details.text("avatarId"),
            hadPin = document.flag("hadPin") == true,
            usesPrimaryAddons = document.flag("usesPrimaryAddons"),
            settings = document["settings"] as? JsonObject,
            progress = fromTv(document["progress"] as? JsonObject, document["watched"] as? JsonArray),
            addons = (document["addons"] as? JsonObject)?.let(::decodeAddons),
            parental = document["parental"] as? JsonObject,
            library = document["library"] as? JsonArray ?: JsonArray(emptyList())
        )
    }

    /**
     * The Android TV's progress and watched items as a progress file: per title, its latest
     * resume point that isn't finished (one entry each, as the desktop keeps them); every watched
     * movie or episode as a watched mark; and the titles finished most recently, for "Because you
     * watched". Points read from a tracker are left out, as [toTvProgress] leaves them out.
     */
    fun fromTv(progress: JsonObject?, watched: JsonArray?): ProgressFile {
        val points = progress.orEmpty().values.mapNotNull { (it as? JsonObject)?.let(::readTvProgress) }
        val entries = points.groupBy { it.contentId }.values.map { forTitle -> forTitle.maxBy { it.lastWatched } }
        val items = watched.orEmpty().mapNotNull { it as? JsonObject }.mapNotNull(::readTvWatched)
        val finished = items
            .groupBy { it.contentId }
            .map { (_, marks) -> marks.maxBy { it.at } }
            .sortedByDescending { it.at }
            .take(MAX_FINISHED)
            .map { FinishedTitle(it.contentId, it.contentType, it.title, it.at) }
        return ProgressFile(
            entries = entries.sortedByDescending { it.lastWatched },
            watched = items.map { it.videoId }.distinct(),
            finished = finished
        )
    }

    private fun readTvProgress(value: JsonObject): ProgressEntry? {
        val contentId = value.text("contentId") ?: return null
        val contentType = value.text("contentType") ?: return null
        val source = value.text("source")
        if (source != null && source != WatchProgress.SOURCE_LOCAL) return null
        val lastWatched = value.long("lastWatched") ?: return null
        val position = value.long("position") ?: 0L
        val duration = value.long("duration") ?: 0L
        if (position <= 0 || duration <= 0 || WatchProgress.isFinishedAt(position, duration)) return null
        return ProgressEntry(
            contentId = contentId,
            contentType = contentType,
            name = value.text("name").orEmpty(),
            poster = value.text("poster"),
            backdrop = value.text("backdrop"),
            logo = value.text("logo"),
            videoId = value.text("videoId") ?: contentId,
            season = value.int("season"),
            episode = value.int("episode"),
            episodeTitle = value.text("episodeTitle"),
            positionMs = position,
            durationMs = duration,
            lastWatched = lastWatched
        )
    }

    private class TvWatched(val contentId: String, val contentType: String, val title: String, val videoId: String, val at: Long)

    private fun readTvWatched(value: JsonObject): TvWatched? {
        val contentId = value.text("contentId") ?: return null
        val contentType = value.text("contentType") ?: return null
        val season = value.int("season")
        val episode = value.int("episode")
        val videoId = if (season != null && episode != null) "$contentId:$season:$episode" else contentId
        return TvWatched(contentId, contentType, value.text("title") ?: contentId, videoId, value.long("watchedAt") ?: 0L)
    }

    // --- Restoring ---

    /**
     * [incoming] added to [local], so nothing watched here since the backup was made is lost:
     * every watched mark of both; per title, the newer resume point, unless that title was
     * finished or caught up here after the backup's point; the finished titles of both. A resume
     * point here for something the backup finished at or after it goes, as on the TV it came from;
     * one newer than that, or for a video watched here too (a rewatch), stays.
     */
    fun mergeProgress(local: ProgressFile, incoming: ProgressFile): ProgressFile {
        val watched = (local.watched + incoming.watched).distinct()
        val localWatched = local.watched.toSet()
        val incomingWatched = incoming.watched.toSet()
        val byTitle = LinkedHashMap<String, ProgressEntry>()
        for (here in local.entries) {
            val finishedThere = incoming.finished.firstOrNull { it.contentId == here.contentId }?.at
            val finishedSince = finishedThere != null && finishedThere >= here.lastWatched
            // Watched marks carry no time: only the backup's finish time can say this one is newer.
            val watchedThere = here.videoId in incomingWatched && here.videoId !in localWatched &&
                (finishedThere == null || finishedSince)
            if (finishedSince || watchedThere) continue
            byTitle[here.contentId] = here
        }
        val restored = HashSet<String>()
        for (entry in incoming.entries) {
            val here = byTitle[entry.contentId]
            if (here != null && here.lastWatched >= entry.lastWatched) continue
            if (entry.videoId in localWatched) continue
            val finishedHere = local.finished.firstOrNull { it.contentId == entry.contentId }?.at
            if (finishedHere != null && finishedHere >= entry.lastWatched) continue
            val caughtUp = local.caughtUp.firstOrNull { it.contentId == entry.contentId }?.at
            if (caughtUp != null && caughtUp >= entry.lastWatched) continue
            byTitle[entry.contentId] = entry
            restored += entry.contentId
        }
        val finished = (local.finished + incoming.finished)
            .groupBy { it.contentId }
            .map { (_, titles) -> titles.maxBy { it.at } }
            .sortedByDescending { it.at }
            .take(MAX_FINISHED)
        return local.copy(
            entries = byTitle.values.toList(),
            watched = watched,
            finished = finished,
            // A title that's in progress again from the backup leaves the caught-up list.
            caughtUp = local.caughtUp.filter { it.contentId !in restored }
        )
    }

    /**
     * The slot a backed-up profile restores into: the main profile into this device's main one
     * whatever either is called, any other into the profile of the same name, ignoring case and
     * spaces at the ends. Null when this device has no such profile.
     */
    fun matchProfile(profile: BackupProfile, candidates: List<DeviceProfile>): DeviceProfile? {
        if (profile.isPrimary) candidates.firstOrNull { it.isPrimary }?.let { return it }
        val key = profile.name.trim()
        if (key.isEmpty()) return null
        return candidates.firstOrNull { it.name.trim().equals(key, ignoreCase = true) }
    }

    /**
     * [current] (a profile's synced settings, `{"features": {...}}`) with each feature [features]
     * names replaced by the backup's; features the backup doesn't have are kept.
     */
    fun withFeatures(current: JsonObject, features: JsonObject): JsonObject {
        val existing = current["features"] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(current + ("features" to JsonObject(existing + features)))
    }

    /**
     * A profile's age limit as the Android TV's backup carries it (`parental`), so a kids profile
     * restored there keeps its limits; null for a profile without any. [maxRating] is a
     * certification level's name, as the website keeps it. Kids rules aren't carried: the TV
     * gives a kids profile its defaults.
     */
    fun parental(isKidsProfile: Boolean, maxRating: String?, allowUnrated: Boolean): JsonObject? {
        val level = CertificationLevel.fromName(maxRating)
        if (!isKidsProfile && level == null && allowUnrated) return null
        return buildJsonObject {
            put("isKidsProfile", isKidsProfile)
            level?.let { put("maxLevel", it.name) }
            put("allowUnrated", allowUnrated)
        }
    }

    // --- Addons ---

    /** The Android TV's addon backup: the links in order, which are switched on, and their names. */
    fun encodeAddons(addons: List<DeviceAddon>): JsonObject = buildJsonObject {
        put("urls", buildJsonArray { addons.forEach { add(JsonPrimitive(it.manifestUrl)) } })
        put("enabled", JsonObject(addons.associate { it.manifestUrl to JsonPrimitive(it.enabled) }))
        put("names", JsonObject(addons.mapNotNull { addon -> addon.name?.let { addon.manifestUrl to JsonPrimitive(it) } }.toMap()))
    }

    /** Null when there's no list of links, so a damaged entry leaves the profile's addons alone. */
    fun decodeAddons(element: JsonObject): List<DeviceAddon>? {
        val urls = (element["urls"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.takeIf { url -> url.isNotBlank() } }
            ?: return null
        val enabled = element["enabled"] as? JsonObject
        val names = element["names"] as? JsonObject
        return urls.distinct().map { url ->
            DeviceAddon(
                manifestUrl = url,
                enabled = (enabled?.get(url) as? JsonPrimitive)?.booleanOrNull ?: true,
                name = (names?.get(url) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            )
        }
    }

    // --- Helpers ---

    private class KnownTitle(val name: String, val type: String, val poster: String?)

    private fun knownTitles(file: ProgressFile): Map<String, KnownTitle> {
        val titles = HashMap<String, KnownTitle>()
        file.finished.forEach { titles[it.contentId] = KnownTitle(it.name, it.contentType, null) }
        file.caughtUp.forEach { titles[it.contentId] = KnownTitle(it.name, it.contentType, it.poster) }
        file.entries.forEach { titles[it.contentId] = KnownTitle(it.name, it.contentType, it.poster) }
        return titles
    }

    internal data class VideoMark(val contentId: String, val season: Int?, val episode: Int?)

    /**
     * A watched video id as the title and episode it is: a title known by [knownIds] itself, or
     * one of its episodes (`<id>:<season>:<episode>`), else an IMDb movie or episode. Null when
     * it can't be told which title and episode it is.
     */
    internal fun parseVideoId(videoId: String, knownIds: Set<String>): VideoMark? {
        if (videoId in knownIds) return VideoMark(videoId, null, null)
        knownIds.filter { videoId.startsWith("$it:") }.maxByOrNull { it.length }?.let { id ->
            return episodeOf(id, videoId.removePrefix("$id:"))
        }
        if (!videoId.startsWith("tt")) return null
        val id = videoId.substringBefore(':')
        if (id == videoId) return VideoMark(id, null, null)
        return episodeOf(id, videoId.substringAfter(':'))
    }

    private fun episodeOf(contentId: String, rest: String): VideoMark? {
        val parts = rest.split(':')
        if (parts.size != 2) return null
        val season = parts[0].toIntOrNull() ?: return null
        val episode = parts[1].toIntOrNull() ?: return null
        return VideoMark(contentId, season, episode)
    }

    private fun tvKey(contentId: String, season: Int?, episode: Int?): String =
        if (season != null && episode != null) "${contentId}_s${season}e$episode" else contentId

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.booleanOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { it.longOrNull ?: it.floatOrNull?.toLong() }

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull

    private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()

    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

    private const val DEFAULT_COLOR = "#1E88E5"
    private val COLOR_HEX = Regex("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$")
}
