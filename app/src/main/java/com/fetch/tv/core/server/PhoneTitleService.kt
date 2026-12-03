package com.fetch.tv.core.server

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import com.fetch.tv.R
import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.parental.CertificationQuery
import com.fetch.tv.core.parental.ParentalControls
import com.fetch.tv.core.remote.RemoteCommand
import com.fetch.tv.core.remote.RemoteCommandBus
import com.fetch.tv.core.tmdb.TmdbService
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.core.util.withAppLocale
import com.fetch.tv.data.remote.api.TraktApi
import com.fetch.tv.data.repository.normalizeContentId
import com.fetch.tv.data.repository.parseContentIds
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.LibraryEntryInput
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.enabledAddons
import com.fetch.tv.domain.model.supportsExtra
import com.fetch.tv.domain.repository.AddonRepository
import com.fetch.tv.domain.repository.CatalogRepository
import com.fetch.tv.domain.repository.LibraryRepository
import com.fetch.tv.domain.repository.MetaRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "PhoneTitleService"

/** A search result on the phone's Find a title page. */
data class PhoneHubTitle(
    val id: String,
    val type: String,
    val name: String,
    val year: String?,
    val poster: String?
)

/** Where a title the phone named ended up: a content id and its kind, or a message why not. */
internal sealed interface PhoneTitleResolution {
    data class Found(val id: String, val type: String) : PhoneTitleResolution
    data class Failed(@StringRes val message: Int) : PhoneTitleResolution
}

/**
 * The phone hub's "send a title to the TV" (#654): search the active profile's addons, open a
 * title's Detail page on the TV, or add it to the profile's watchlist.
 *
 * Every title goes through the active profile's parental limits first, with the rating looked
 * up when needed, the same check the TV makes before autoplay. So a kids profile can't be sent to
 * a title its limits hide, and the search never lists one. None of this changes settings, so it
 * isn't behind the parent PIN, just as browsing and adding to the watchlist on the TV aren't.
 */
@Singleton
class PhoneTitleService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val remoteCommandBus: RemoteCommandBus,
    private val parentalControls: ParentalControls,
    private val addonRepository: AddonRepository,
    private val catalogRepository: CatalogRepository,
    private val metaRepository: MetaRepository,
    private val libraryRepository: LibraryRepository,
    private val tmdbService: TmdbService,
    private val traktApi: TraktApi
) {
    private fun text(@StringRes id: Int, vararg args: Any): String = context.withAppLocale().getString(id, *args)

    /**
     * Titles for [query] from every enabled addon catalog that searches with nothing else
     * required, movies and series only, with the active profile's limits applied.
     */
    suspend fun search(query: String): Result<List<PhoneHubTitle>> {
        val text = query.trim()
        if (text.length < MIN_QUERY_LENGTH) return Result.success(emptyList())
        val targets = addonRepository.getInstalledAddons().first().enabledAddons().flatMap { addon ->
            addon.catalogs
                .filter { catalog ->
                    PhoneTitleLinks.normalizeType(catalog.apiType) != null &&
                        catalog.supportsExtra("search") &&
                        catalog.extra.none { it.isRequired && !it.name.equals("search", ignoreCase = true) }
                }
                .map { addon to it }
        }
        if (targets.isEmpty()) return Result.failure(IllegalStateException(text(R.string.phone_web_titles_no_addons)))
        val rows = coroutineScope {
            targets.map { (addon, catalog) ->
                async {
                    // One addon that throws (bad JSON, a dropped connection) must not sink the others.
                    runSuspendCatching {
                        withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                            catalogRepository.getCatalog(
                                addonBaseUrl = addon.baseUrl,
                                addonId = addon.id,
                                addonName = addon.displayName,
                                catalogId = catalog.id,
                                catalogName = catalog.name,
                                type = catalog.apiType,
                                extraArgs = mapOf("search" to text),
                                posterScreen = com.fetch.tv.core.poster.CustomPosterScreen.SEARCH
                            ).first { it !is NetworkResult.Loading }
                        }
                    }.getOrNull()
                }
            }.awaitAll()
        }
        val items = rows.flatMap { (it as? NetworkResult.Success)?.data?.items.orEmpty() }
        if (items.isEmpty() && rows.none { it is NetworkResult.Success }) {
            return Result.failure(IllegalStateException(text(R.string.phone_web_titles_search_failed)))
        }
        // Interleave the catalogs so the best match from each comes first, as on the TV.
        val merged = interleave(rows.map { (it as? NetworkResult.Success)?.data?.items.orEmpty() })
            .filter { PhoneTitleLinks.normalizeType(it.apiType) != null && it.name.isNotBlank() }
            .distinctBy { "${PhoneTitleLinks.normalizeType(it.apiType)}:${it.imdbId ?: it.id}" }
        return Result.success(
            parentalControls.filterPreviews(merged).take(MAX_RESULTS).map { it.toPhoneTitle() }
        )
    }

    /** Opens the title [input] names on the TV, through the deep-link path. */
    suspend fun open(input: String, type: String?): PhoneHubResult {
        val (id, kind) = when (val resolved = resolve(input, type)) {
            is PhoneTitleResolution.Failed -> return PhoneHubResult(false, text(resolved.message))
            is PhoneTitleResolution.Found -> resolved
        }
        if (!allowed(id, kind, knownCertification = null)) {
            return PhoneHubResult(false, text(R.string.phone_web_title_hidden), blocked = true)
        }
        return if (remoteCommandBus.send(RemoteCommand.OpenTitle(kind, id))) {
            PhoneHubResult(true, text(R.string.phone_web_title_opened))
        } else {
            PhoneHubResult(false, text(R.string.phone_web_error_busy))
        }
    }

    /**
     * Adds the title [input] names to the active profile's watchlist (its default list: the
     * Trakt watchlist when Trakt keeps it, otherwise Fetch's own). [name] and [poster], from the
     * phone's search result, stand in when no addon describes the title.
     */
    suspend fun addToLibrary(input: String, type: String?, name: String?, poster: String?): PhoneHubResult {
        val found = when (val resolved = resolve(input, type)) {
            is PhoneTitleResolution.Failed -> return PhoneHubResult(false, text(resolved.message))
            is PhoneTitleResolution.Found -> resolved
        }
        // The library keys titles by IMDb id where there is one, as the TV's own Add does.
        val id = canonicalId(found.id, found.type)
        val meta = loadMeta(found.type, id) ?: if (id != found.id) loadMeta(found.type, found.id) else null
        if (!allowed(id, found.type, meta?.ageRating, meta?.imdbId)) {
            return PhoneHubResult(false, text(R.string.phone_web_title_hidden), blocked = true)
        }
        val entry = meta?.toLibraryEntry(id, found.type)
            ?: name?.trim()?.takeIf { it.isNotEmpty() }?.let { title -> fallbackEntry(id, found.type, title, poster) }
            ?: return PhoneHubResult(false, text(R.string.phone_web_title_not_found))
        return try {
            if (libraryRepository.isInLibrary(entry.itemId, entry.itemType).first()) {
                PhoneHubResult(true, text(R.string.phone_web_title_already_added, entry.title))
            } else {
                libraryRepository.toggleDefault(entry)
                PhoneHubResult(true, text(R.string.phone_web_title_added, entry.title))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't add ${entry.itemId} from the phone: ${e.message}")
            PhoneHubResult(false, text(R.string.phone_web_title_add_failed))
        }
    }

    /** [input] as a content id and kind, looking up what a link or bare id doesn't say. */
    internal suspend fun resolve(input: String, type: String?): PhoneTitleResolution {
        val ref = PhoneTitleLinks.parse(input, type)
            ?: return PhoneTitleResolution.Failed(R.string.phone_web_title_not_recognized)
        return when (ref) {
            is PhoneTitleRef.Id -> when {
                ref.type != null -> PhoneTitleResolution.Found(ref.id, ref.type)
                ref.id.startsWith("tt") -> tmdbService.imdbContentType(ref.id)
                    ?.let { PhoneTitleResolution.Found(ref.id, it) }
                    ?: PhoneTitleResolution.Failed(R.string.phone_web_title_not_found)
                // A TMDB number names a movie and a series alike.
                else -> PhoneTitleResolution.Failed(R.string.phone_web_title_needs_type)
            }
            is PhoneTitleRef.TraktSlug -> traktId(ref)
                ?.let { PhoneTitleResolution.Found(it, ref.type) }
                ?: PhoneTitleResolution.Failed(R.string.phone_web_title_not_found)
        }
    }

    private suspend fun traktId(ref: PhoneTitleRef.TraktSlug): String? = try {
        val ids = if (ref.type == "movie") {
            traktApi.getMovieSummary(ref.slug).takeIf { it.isSuccessful }?.body()?.ids
        } else {
            traktApi.getShowSummary(ref.slug).takeIf { it.isSuccessful }?.body()?.ids
        }
        // Only ids the addons know: IMDb, else TMDB. A Trakt-only id opens nothing.
        ids?.let { normalizeContentId(it) }?.takeIf { it.startsWith("tt") || it.startsWith("tmdb:") }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't read Trakt ${ref.type} ${ref.slug}: ${e.message}")
        null
    }

    /** The active profile's limits, as [ParentalControls.isAllowedResolved] judges them. */
    private suspend fun allowed(id: String, type: String, knownCertification: String?, imdbId: String? = null): Boolean {
        if (!parentalControls.filtersContent()) return true
        return parentalControls.isAllowedResolved(
            CertificationQuery(
                contentId = id,
                type = ContentType.fromString(type),
                imdbId = imdbId ?: id.takeIf { it.startsWith("tt") },
                knownCertification = knownCertification
            )
        )
    }

    private suspend fun canonicalId(id: String, type: String): String {
        val tmdb = parseContentIds(id).tmdb ?: return id
        if (!id.startsWith("tmdb:")) return id
        return runSuspendCatching { tmdbService.tmdbToImdb(tmdb, type) }.getOrNull()?.takeIf { it.isNotBlank() } ?: id
    }

    private suspend fun loadMeta(type: String, id: String): Meta? = try {
        withTimeoutOrNull(META_TIMEOUT_MS) {
            metaRepository.getMetaFromAllAddons(type, id).first { it !is NetworkResult.Loading }
        }.let { (it as? NetworkResult.Success)?.data }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun Meta.toLibraryEntry(id: String, type: String): LibraryEntryInput {
        val ids = parseContentIds(id)
        return LibraryEntryInput(
            itemId = id,
            itemType = type,
            title = name,
            year = yearOf(releaseInfo)?.toIntOrNull(),
            traktId = ids.trakt,
            imdbId = ids.imdb ?: imdbId?.takeIf { it.startsWith("tt") },
            tmdbId = ids.tmdb,
            poster = poster,
            posterShape = posterShape,
            background = background,
            logo = logo,
            description = description,
            releaseInfo = releaseInfo,
            imdbRating = imdbRating,
            genres = genres
        )
    }

    private fun fallbackEntry(id: String, type: String, title: String, poster: String?): LibraryEntryInput {
        val ids = parseContentIds(id)
        return LibraryEntryInput(
            itemId = id,
            itemType = type,
            title = title.take(MAX_NAME_LENGTH),
            imdbId = ids.imdb,
            tmdbId = ids.tmdb,
            poster = poster?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        )
    }

    private fun MetaPreview.toPhoneTitle() = PhoneHubTitle(
        id = id,
        type = PhoneTitleLinks.normalizeType(apiType) ?: apiType,
        name = name,
        year = yearOf(releaseInfo),
        poster = poster?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    )

    companion object {
        const val MIN_QUERY_LENGTH = 2
        const val MAX_RESULTS = 40
        private const val MAX_NAME_LENGTH = 300
        private const val SEARCH_TIMEOUT_MS = 12_000L
        private const val META_TIMEOUT_MS = 10_000L
        private val YEAR = Regex("(\\d{4})")

        internal fun yearOf(releaseInfo: String?): String? = releaseInfo?.let { YEAR.find(it)?.value }

        /** The first of each list, then the second of each, and so on. */
        internal fun <T> interleave(lists: List<List<T>>): List<T> {
            val longest = lists.maxOfOrNull { it.size } ?: 0
            return (0 until longest).flatMap { index -> lists.mapNotNull { it.getOrNull(index) } }
        }
    }
}
