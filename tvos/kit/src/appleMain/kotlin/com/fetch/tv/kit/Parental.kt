package com.fetch.tv.kit

import com.fetch.tv.core.parental.CertificationLevel
import com.fetch.tv.core.parental.ContentCertifications
import com.fetch.tv.core.parental.ContentRestriction
import com.fetch.tv.core.parental.KidsRules
import com.fetch.tv.core.parental.KidsScreenTimeDay
import com.fetch.tv.core.parental.KidsScreenTimeStatus
import com.fetch.tv.core.parental.kidsScreenTimeStatus
import com.fetch.tv.data.tmdb.Certification
import com.fetch.tv.data.tmdb.TmdbCertifications
import com.fetch.tv.data.website.device.DeviceFiles
import com.fetch.tv.data.website.device.DeviceProfile
import com.fetch.tv.domain.model.MetaPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What the open profile may see, from the website: its age limit, and a kids profile's rules
 * (the Android TV's [KidsRules.Default] when the website has none yet). Rules apply to kids
 * profiles only, as on the Android TV.
 */
internal class ProfileLimits(val restriction: ContentRestriction, val rules: KidsRules?) {
    /** Whether any title can be hidden: an age limit, or "approved titles only". */
    val filters: Boolean get() = restriction.isRestricted || rules?.approvedTitlesOnly == true

    /**
     * Whether Live TV is offered: not to a kids profile or one with an age limit, as the Android
     * TV's `isRestricted`. Channels carry no rating to check.
     */
    val allowsLiveTv: Boolean get() = rules == null && !restriction.isRestricted

    companion object {
        val None = ProfileLimits(ContentRestriction.Unrestricted, null)

        fun of(profile: DeviceProfile?): ProfileLimits {
            profile ?: return None
            val restriction = ContentRestriction(CertificationLevel.fromName(profile.maxRating), profile.allowUnrated)
            val rules = if (profile.isKidsProfile) profile.kidsRules ?: KidsRules.Default else null
            return ProfileLimits(restriction, rules)
        }
    }
}

/**
 * A title to check: its own [rating] when its source gave one, and its IMDb id. The rating is
 * read by its label alone, as the Android TV reads it: the `country` an addon lists is where
 * the title was made, not whose rating it is.
 */
internal data class TitleRef(
    val id: String,
    val type: String,
    val rating: String? = null,
    val imdbId: String? = null,
    /** Other ids known to be the same title (the `tmdb:` id a cast page opened it by, say), for a parent's approvals. */
    val aliases: List<String> = emptyList()
) {
    /** The IMDb id TMDB is asked about; null for a title without one. */
    val imdb: String? get() = (imdbId ?: id).trim().substringBefore(':').takeIf { it.startsWith("tt") }

    /** TMDB's own id, for a title from a cast page (`tmdb:123`) without an IMDb id. */
    val tmdb: Int? get() = if (imdb == null) id.removePrefix("tmdb:").takeIf { id.startsWith("tmdb:") }?.toIntOrNull() else null

    /** The cache key: one per movie or show, whatever addon listed it. */
    val key: String? get() = (imdb ?: tmdb?.let { "tmdb:$it" })?.let { "${if (TmdbCertifications.isSeries(type)) "series" else "movie"}:$it" }
}

internal fun MetaPreview.toRef() = TitleRef(id, rawType, ageRating, imdbId)

internal fun MetaSummary.toRef() = TitleRef(id, type)

/** A rating TMDB gave (or that it had none: [rating] null), and when. */
@Serializable
internal data class CachedCertification(val rating: String? = null, val country: String? = null, val savedAt: Long = 0L)

@Serializable
internal data class CertificationFile(val titles: Map<String, CachedCertification> = emptyMap())

/**
 * Hides what the open profile may not see, as the Android TV and the desktop do: a kids
 * profile's approved titles always show; with "approved titles only" nothing else does;
 * otherwise a title shows when its age rating is within the profile's limit. The rating is the
 * one its addon gave, else TMDB's (with the profile's TMDB key), looked up at most
 * [MAX_LOOKUPS] at a time and kept on disk for [CACHE_TTL_MS]. A title with none, or none found
 * within [LOOKUP_WAIT_MS], counts as unrated, which the profile's "allow unrated" decides.
 */
internal class ParentalGate(
    private val scope: CoroutineScope,
    private val files: DeviceFiles,
    private val tmdb: TmdbCertifications,
    private val now: () -> Long
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val cache: HashMap<String, CachedCertification> by lazy {
        val saved = files.read(CACHE_FILE)?.let {
            try {
                json.decodeFromString(CertificationFile.serializer(), it).titles
            } catch (_: Exception) {
                null
            }
        }.orEmpty()
        HashMap(saved)
    }

    /** When a lookup last failed, by key, so a failing TMDB isn't asked again at once. */
    private val failedAt = HashMap<String, Long>()
    private val inFlight = HashMap<String, Deferred<CachedCertification?>>()
    private val lookups = Semaphore(MAX_LOOKUPS)
    private var saveJob: Job? = null

    /**
     * Whether [ref] shows under [limits]: true or false once known, null while its rating is
     * still to be looked up.
     */
    fun decide(ref: TitleRef, limits: ProfileLimits): Boolean? {
        val rules = limits.rules
        if (rules != null && rules.isApproved(listOfNotNull(ref.id, ref.imdbId) + ref.aliases)) return true
        if (rules?.approvedTitlesOnly == true) return false
        val restriction = limits.restriction
        if (!restriction.isRestricted) return true
        if (ContentCertifications.levelOf(ref.rating) != null) {
            return restriction.allowsCertification(ref.rating)
        }
        val known = known(ref) ?: return null
        return restriction.allowsCertification(known.rating, known.country)
    }

    /** [items] that show under [limits], looking up the ratings it needs; for lists and rows. */
    suspend fun <T> filter(items: List<T>, limits: ProfileLimits, ref: (T) -> TitleRef): List<T> {
        if (!limits.filters || items.isEmpty()) return items
        val pending = items.map(ref).filter { decide(it, limits) == null }.mapNotNull { r -> lookup(r) }
        if (pending.isNotEmpty()) withTimeoutOrNull(LOOKUP_WAIT_MS) { pending.awaitAll() }
        return items.filter { item -> decide(ref(item), limits) ?: limits.restriction.allowUnrated }
    }

    /**
     * [items] that show under [limits] from what is known now, without waiting: one whose rating
     * isn't known yet is left out until it is (the lookup starts here). For Continue Watching.
     */
    fun filterNow(items: List<ProgressSummary>, limits: ProfileLimits): List<ProgressSummary> {
        if (!limits.filters) return items
        return items.filter { item ->
            val ref = TitleRef(item.contentId, item.contentType)
            decide(ref, limits) ?: run {
                lookup(ref)
                false
            }
        }
    }

    /**
     * The rating known for [ref]: TMDB's, or unrated for a title TMDB can't be asked about. One
     * kept longer than [CACHE_TTL_MS] isn't known any more: it is looked up again, and until
     * then the title is treated as one not yet looked up.
     */
    private fun known(ref: TitleRef): CachedCertification? {
        val key = ref.key ?: return UNRATED
        if (!tmdb.isConfigured) return UNRATED
        val cached = cache[key] ?: return null
        if (now() - cached.savedAt < CACHE_TTL_MS) return cached
        lookup(ref)
        return null
    }

    /** Starts (or joins) the TMDB lookup for [ref]; null when there is nothing to look up now. */
    private fun lookup(ref: TitleRef): Deferred<CachedCertification?>? {
        val key = ref.key ?: return null
        val imdb = ref.imdb
        val tmdbId = ref.tmdb
        if (!tmdb.isConfigured) return null
        inFlight[key]?.let { return it }
        failedAt[key]?.let { if (now() - it < RETRY_AFTER_MS) return null }
        val job = scope.async {
            val found = try {
                lookups.withPermit {
                    if (imdb != null) tmdb.certification(imdb, ref.type) else tmdb.certificationByTmdb(tmdbId ?: 0, ref.type)
                }.toCached()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failedAt[key] = now()
                null
            }
            inFlight.remove(key)
            if (found != null) {
                cache[key] = found
                failedAt.remove(key)
                scheduleSave()
            }
            found
        }
        inFlight[key] = job
        return job
    }

    private fun Certification?.toCached() = CachedCertification(this?.rating, this?.country, now())

    private fun scheduleSave() {
        if (saveJob?.isActive == true) return
        saveJob = scope.launch {
            delay(SAVE_DELAY_MS)
            val fresh = cache.filterValues { now() - it.savedAt < CACHE_TTL_MS }
            files.write(CACHE_FILE, json.encodeToString(CertificationFile.serializer(), CertificationFile(fresh)))
        }
    }

    companion object {
        const val CACHE_FILE = "certifications.json"
        const val MAX_LOOKUPS = 6
        const val LOOKUP_WAIT_MS = 10_000L
        const val RETRY_AFTER_MS = 5 * 60 * 1000L
        const val CACHE_TTL_MS = 30L * 24 * 60 * 60 * 1000
        const val SAVE_DELAY_MS = 2_000L
        private val UNRATED = CachedCertification()
    }
}

/**
 * A kids profile's screen time on this Apple TV, one file per profile: what has played today,
 * counted from the player's progress reports, against its daily allowance and bedtime.
 */
internal class ScreenTimeKeeper(private val files: DeviceFiles, private val now: () -> Long) {
    private val json = Json { ignoreUnknownKeys = true }

    /** The last report: slot, wall-clock time and position. */
    private var lastReport: Triple<Int, Long, Long>? = null

    fun day(slot: Int, today: String): KidsScreenTimeDay {
        val saved = files.read(path(slot))?.let {
            try {
                json.decodeFromString(KidsScreenTimeDay.serializer(), it)
            } catch (_: Exception) {
                null
            }
        }
        return (saved ?: KidsScreenTimeDay(today)).forDate(today)
    }

    fun status(slot: Int, rules: KidsRules?, today: String, minuteOfDay: Int): KidsScreenTimeStatus =
        if (rules == null) KidsScreenTimeStatus.Allowed(null) else kidsScreenTimeStatus(rules, day(slot, today), minuteOfDay, now())

    /**
     * The player of [slot] is at [positionMs]: adds what played since its last report, the
     * smaller of the wall-clock time and how far the position moved (so a pause counts nothing,
     * and a seek no more than the time that passed), at most [MAX_STEP_MS].
     */
    fun report(slot: Int, positionMs: Long, today: String) {
        val wallNow = now()
        val last = lastReport
        lastReport = Triple(slot, wallNow, positionMs)
        if (last == null || last.first != slot) return
        val step = minOf(wallNow - last.second, positionMs - last.third, MAX_STEP_MS)
        if (step <= 0L) return
        val day = day(slot, today)
        save(slot, day.copy(watchedMs = day.watchedMs + step))
    }

    /** Playback stopped: the next report starts counting afresh. */
    fun stopped() {
        lastReport = null
    }

    /**
     * A parent added [minutes] for [slot]: to today's allowance (of [dailyMinutes]), and past
     * bedtime (from now, or from the end of time added before), as on the Android TV. Time
     * watched past the allowance (a title finishing after the limit) doesn't eat into it.
     */
    fun grant(slot: Int, minutes: Int, today: String, dailyMinutes: Int?) {
        val day = day(slot, today)
        val overrun = if (dailyMinutes == null) 0 else {
            val watchedMinutes = ((day.watchedMs + 59_999) / 60_000).toInt()
            maxOf(0, watchedMinutes - dailyMinutes - day.extraMinutes)
        }
        save(
            slot,
            day.copy(
                extraMinutes = day.extraMinutes + overrun + minutes,
                bedtimeLiftedUntilMs = maxOf(day.bedtimeLiftedUntilMs, now()) + minutes * 60_000L
            )
        )
    }

    /** A parent lifted [slot]'s limits until midnight. */
    fun unlockForDay(slot: Int, today: String) {
        save(slot, day(slot, today).copy(unlockedForDay = true))
    }

    private fun save(slot: Int, day: KidsScreenTimeDay) =
        files.write(path(slot), json.encodeToString(KidsScreenTimeDay.serializer(), day))

    private fun path(slot: Int) = DeviceProfile.folderOf(slot) + FILE

    companion object {
        const val FILE = "screen-time.json"

        /** The player reports every 10 s; a longer gap means it was paused or not reporting. */
        const val MAX_STEP_MS = 15_000L
    }
}
