package com.fetch.tv.kit

import com.fetch.tv.core.addon.AddonUrls
import com.fetch.tv.core.streams.supportsResource
import com.fetch.tv.core.util.currentTimeMillis
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.history.WatchHistory
import com.fetch.tv.data.history.episodeTag
import com.fetch.tv.data.history.remainingLabel
import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.create
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.ContinueWatchingSortMode
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.requiredBrowseExtraArgs
import com.fetch.tv.domain.model.supportsExtra
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.time.Clock

/** A request in flight; cancel it when its screen goes away. (Not "Cancellable": Combine has one.) */
class FetchRequest internal constructor(private val job: Job) {
    fun cancel() = job.cancel()
}

/**
 * What the Apple TV app calls into. Each call takes a completion that runs on the main queue
 * with either a result or an error message, never both; a cancelled call doesn't complete.
 * Callbacks rather than suspend functions: they are plain closures in Swift, with no Kotlin
 * coroutine types in the header (SKIE, which would bridge those, lags new Kotlin releases).
 * Swift wraps them in `async` functions with `withCheckedThrowingContinuation`.
 *
 * Use it from the main thread only.
 */
class FetchKit internal constructor(
    private val addons: AddonClient,
    private val scope: CoroutineScope,
    private val progressStore: ProgressStore
) {
    /** Keeps nothing on disk (watch progress is forgotten when the app quits). */
    constructor() : this(AddonClient.create(), MainScope(), ProgressStore(null))

    /** Keeps watch progress in [storageDirectory] (the app's Application Support folder). */
    constructor(storageDirectory: String) : this(AddonClient.create(), MainScope(), ProgressStore(storageDirectory))

    /** Installed addons, in the order they were installed. */
    private val installed = LinkedHashMap<String, Addon>()

    /** Detail pages opened, by id, so playback progress can be saved against their episodes. */
    private val metas = HashMap<String, Meta>()

    private var progress: ProgressFile = progressStore.load()

    // --- Addons ---

    /** Fetches the manifest at [link] (`https://…` or `stremio://…`) and keeps the addon. */
    fun install(link: String, completion: (AddonSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val addon = addons.fetchAddon(link)
        installed[addon.id] = addon
        addon.toSummary(manifestUrl = AddonUrls.manifest(addon.baseUrl))
    }

    /** Forgets an installed addon. */
    fun uninstall(addonId: String) {
        installed.remove(addonId)
    }

    /** Puts the installed addons in the order of [addonIds]; the order meta and sources use. */
    fun reorder(addonIds: List<String>) {
        val ordered = addonIds.mapNotNull { id -> installed[id]?.let { id to it } } +
            installed.filterKeys { it !in addonIds }.toList()
        installed.clear()
        ordered.forEach { (id, addon) -> installed[id] = addon }
    }

    // --- Browsing ---

    /** One page of [catalog]; [skip] is how many titles earlier pages held. */
    fun catalog(catalog: CatalogSummary, skip: Int, completion: (List<MetaSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val (addon, descriptor) = find(catalog)
        val extra = descriptor.requiredBrowseExtraArgs() ?: emptyMap()
        addons.catalog(addon, descriptor, skip = skip, extra = extra).map { it.toSummary() }
    }

    /**
     * Home's rows: the first page of every catalog that can be browsed without picking a
     * filter, in addon order. A catalog that fails or is slow is left out, not an error.
     */
    fun home(completion: (List<CatalogRow>?, String?) -> Unit): FetchRequest = run(completion) {
        rows(browsable()) { addon, descriptor ->
            addons.catalog(addon, descriptor, extra = descriptor.requiredBrowseExtraArgs() ?: emptyMap())
        }
    }

    /** [query] in every catalog that takes a search, one row per catalog that found something. */
    fun search(query: String, completion: (List<CatalogRow>?, String?) -> Unit): FetchRequest = run(completion) {
        val searchable = installed.values.flatMap { addon ->
            addon.catalogs.filter { it.supportsExtra("search") }.map { addon to it }
        }
        rows(searchable) { addon, descriptor -> addons.search(addon, descriptor, query.trim()) }
    }

    /** The detail page for [id], from the first addon that has it. */
    fun meta(type: String, id: String, completion: (MetaDetail?, String?) -> Unit): FetchRequest = run(completion) {
        val meta = addons.meta(installed.values.toList(), type, id)
            ?: error("No addon has details for this title")
        metas[meta.id] = meta
        meta.toDetail(progress.watched.toSet())
    }

    /**
     * Sources for [videoId] (a movie's id, or an episode's): [onAnswer] gets each addon's
     * answer as it comes, then [onDone] runs once all have answered or timed out.
     */
    fun streams(type: String, videoId: String, onAnswer: (AddonStreams) -> Unit, onDone: () -> Unit): FetchRequest =
        FetchRequest(scope.launch {
            val askable = installed.values.filter { it.supportsResource("stream", type, videoId) }
            addons.streamsAsAnswered(askable, type, videoId).collect { result ->
                onAnswer(AddonStreams(result.addon.displayName, result.streams.map { it.toSummary() }, result.error))
            }
            onDone()
        })

    // --- Watch progress ---

    /** Continue Watching, newest first: titles in progress and Next Up episodes that have aired. */
    fun continueWatching(): List<ProgressSummary> {
        val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
        return WatchHistory.continueWatchingRows(progress, today, showUnaired = false, sort = ContinueWatchingSortMode.DEFAULT)
            .first.map { it.toProgressSummary() }
    }

    /**
     * Saves how far [videoId] of [contentId] has played. Needs the title's detail page opened
     * through [meta] first; otherwise it is ignored. Finishing an episode makes the next one
     * Next Up, as on the other apps.
     */
    fun recordProgress(contentId: String, videoId: String, positionMs: Long, durationMs: Long) {
        val meta = metas[contentId] ?: return
        val episodes = meta.videos.filter { it.season != null && it.episode != null }
        val target = PlaybackTarget(
            contentId = meta.id,
            contentType = meta.rawType,
            name = meta.name,
            poster = meta.poster,
            backdrop = meta.background,
            logo = meta.logo,
            video = episodes.firstOrNull { it.id == videoId },
            episodes = episodes
        )
        update(WatchHistory.record(progress, target, positionMs, durationMs, now = currentTimeMillis()))
    }

    /** Where to resume [videoId], in seconds; 0 to start from the beginning. */
    fun resumeSeconds(videoId: String): Long = WatchHistory.resumeSeconds(progress, videoId) ?: 0

    /** Takes [contentId] off Continue Watching until it is watched again. */
    fun hideFromContinueWatching(contentId: String) {
        update(WatchHistory.hide(progress, contentId, now = currentTimeMillis()))
    }

    /** Cancels everything in flight; the kit can't be used afterwards. */
    fun close() = scope.cancel()

    // --- Internals ---

    private fun update(file: ProgressFile) {
        if (file == progress) return
        progress = file
        progressStore.save(file)
    }

    private fun find(catalog: CatalogSummary): Pair<Addon, CatalogDescriptor> {
        val addon = installed[catalog.addonId] ?: error("That addon isn't installed")
        val descriptor = addon.catalogs.firstOrNull { it.apiType == catalog.type && it.id == catalog.id }
            ?: error("${addon.displayName} no longer has the catalog ${catalog.name}")
        return addon to descriptor
    }

    private fun browsable(): List<Pair<Addon, CatalogDescriptor>> = installed.values.flatMap { addon ->
        addon.catalogs
            .filter { !it.isSearchOnlyCatalog() && it.requiredBrowseExtraArgs() != null }
            .filter { !it.hasExplicitShowInHome || it.showInHome }
            .map { addon to it }
    }

    /** Loads [catalogs] at once, each cut off after [ROW_TIMEOUT_MS]; rows that came back empty are dropped. */
    private suspend fun rows(
        catalogs: List<Pair<Addon, CatalogDescriptor>>,
        load: suspend (Addon, CatalogDescriptor) -> List<com.fetch.tv.domain.model.MetaPreview>
    ): List<CatalogRow> = coroutineScope {
        catalogs.map { (addon, descriptor) ->
            async {
                val items = try {
                    withTimeoutOrNull(ROW_TIMEOUT_MS) { load(addon, descriptor) }.orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                if (items.isEmpty()) null
                else CatalogRow(descriptor.toSummary(addon.id), "${descriptor.name} · ${addon.displayName}", items.map { it.toSummary() })
            }
        }.awaitAll().filterNotNull()
    }

    private fun <T : Any> run(completion: (T?, String?) -> Unit, block: suspend () -> T): FetchRequest =
        FetchRequest(scope.launch {
            val result = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                completion(null, e.message ?: "Something went wrong")
                return@launch
            }
            completion(result, null)
        })

    private companion object {
        const val ROW_TIMEOUT_MS = 15_000L
    }
}

/** Defaults the app starts from. */
object FetchDefaults {
    /** Cinemeta, which the app installs when nothing is installed yet. */
    val cinemetaManifest: String = "https://v3-cinemeta.strem.io/manifest.json"
}

internal fun Meta.toDetail(watched: Set<String>): MetaDetail {
    val episodes = videos.filter { it.season != null && it.episode != null }
    val seasons = episodes.groupBy { it.season!! }
        .toList()
        // Specials (season 0) after the real seasons.
        .sortedWith(compareBy({ it.first == 0 }, { it.first }))
        .map { (number, list) ->
            SeasonSummary(
                number = number,
                name = if (number == 0) "Specials" else "Season $number",
                episodes = list.sortedBy { it.episode }.map { v ->
                    EpisodeSummary(
                        id = v.id,
                        season = number,
                        episode = v.episode!!,
                        title = v.title.ifBlank { "Episode ${v.episode}" },
                        overview = v.overview,
                        thumbnail = v.thumbnail,
                        released = v.released?.take(10),
                        watched = v.id in watched
                    )
                }
            )
        }
    return MetaDetail(
        id = id,
        type = rawType,
        name = name,
        poster = poster,
        background = background,
        logo = logo,
        overview = description,
        releaseInfo = releaseInfo,
        runtime = runtime,
        genres = genres,
        imdbRating = imdbRating?.let { com.fetch.tv.core.util.formatFixed(it.toDouble(), 1) },
        seasons = seasons
    )
}

internal fun Stream.toSummary(): StreamSummary {
    val playable = url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    val reason = when {
        playable != null -> null
        infoHash != null -> "Torrent: needs a debrid addon"
        externalUrl != null -> "Opens outside Fetch"
        ytId != null -> "YouTube"
        else -> "No link"
    }
    return StreamSummary(
        addonName = addonName,
        name = name?.trim().orEmpty().ifEmpty { addonName },
        detail = listOfNotNull(title, description).joinToString("\n").trim(),
        url = playable,
        unplayableReason = reason
    )
}

internal fun ProgressEntry.toProgressSummary(): ProgressSummary {
    val tag = episodeTag(season, episode)
    val left = remainingLabel(this)
    val label = when {
        upNext -> listOfNotNull("Next Up", tag).joinToString(" · ")
        else -> listOfNotNull(tag, left).joinToString(" · ")
    }
    return ProgressSummary(
        contentId = contentId,
        contentType = contentType,
        name = name,
        poster = poster,
        background = backdrop,
        videoId = videoId,
        season = season ?: 0,
        episode = episode ?: 0,
        episodeTitle = episodeTitle,
        upNext = upNext,
        label = label,
        fraction = if (durationMs > 0) (positionMs.toDouble() / durationMs).coerceIn(0.0, 1.0)
        else (remotePercent?.toDouble() ?: 0.0) / 100.0
    )
}
