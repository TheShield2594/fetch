package com.fetch.tv.data.website

import android.content.Context
import android.util.Log
import com.fetch.tv.R
import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.FetchListCollectionSource
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.TmdbCollectionMediaType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fills a collection row from one of the active profile's lists on the Fetch website, the
 * source that lets a list made on the website become a row without Trakt. The row follows the
 * list's own order on the website, read a page at a time (see [FetchWebsiteClient.listMetas]).
 */
@Singleton
class FetchListSourceResolver @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val client: FetchWebsiteClient,
    private val sync: FetchWebsiteSyncService
) {
    fun resolve(source: FetchListCollectionSource): Flow<NetworkResult<CatalogRow>> = flow {
        emit(NetworkResult.Loading)
        val profile = sync.activeWebsiteProfile()
        if (profile == null) {
            emit(NetworkResult.Error(appContext.getString(R.string.website_list_source_not_signed_in)))
            return@flow
        }
        val types = when (source.mediaType) {
            TmdbCollectionMediaType.MOVIE -> listOf("movie")
            TmdbCollectionMediaType.TV -> listOf("series")
            null -> listOf("movie", "series")
        }
        try {
            val token = sync.profileToken(profile.id)
            val metas = types.flatMap { type -> client.listMetas(profile.id, token, source.listId, type) }
            // The catalog is read per type; a row of both is put back in the list's own order,
            // which the list's items give (#1189). Without them the row still shows, films first.
            val ordered = if (types.size > 1) {
                runSuspendCatching { client.listItems(profile.id, token, source.listId) }
                    .onFailure { Log.w(TAG, "Couldn't read the list's order; films then shows", it) }
                    .map { inListOrder(metas, it) }
                    .getOrDefault(metas)
            } else {
                metas
            }
            val items = ordered.map { it.toPreview() }
            emit(NetworkResult.Success(source.toRow(items)))
        } catch (error: CancellationException) {
            throw error
        } catch (error: FetchWebsiteException) {
            emit(
                NetworkResult.Error(
                    if (error.status == 404) appContext.getString(R.string.website_list_source_missing) else error.message.orEmpty(),
                    error.status
                )
            )
        } catch (error: Exception) {
            emit(NetworkResult.Error(error.message ?: appContext.getString(R.string.website_list_source_failed)))
        }
    }

    private fun FetchListCollectionSource.toRow(items: List<MetaPreview>): CatalogRow {
        val rawType = if (mediaType == TmdbCollectionMediaType.TV) "series" else "movie"
        return CatalogRow(
            addonId = "fetch",
            addonName = appContext.getString(R.string.website_name),
            addonBaseUrl = "",
            catalogId = "fetch_$listId",
            catalogName = title,
            type = ContentType.fromString(rawType),
            rawType = rawType,
            items = items,
            isLoading = false,
            hasMore = false,
            currentPage = 1,
            supportsSkip = false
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

    internal companion object {
        private const val TAG = "FetchListSource"

        /**
         * [metas] in the order of [order], the list's items as the website orders them ("My order").
         * A title missing from [order] (added between the two reads, say) keeps its place after
         * the rest, in the order it came.
         */
        internal fun inListOrder(metas: List<WebsiteMeta>, order: List<WebsiteListItem>): List<WebsiteMeta> {
            val position = HashMap<String, Int>(order.size)
            order.forEachIndexed { index, item -> position.putIfAbsent(key(item.type, item.imdbId), index) }
            return metas.withIndex()
                .sortedWith(compareBy({ position[key(it.value.type, it.value.id)] ?: Int.MAX_VALUE }, { it.index }))
                .map { it.value }
        }

        private fun key(type: String, id: String) = (if (type == "series") "series" else "movie") + ":" + id
    }
}
