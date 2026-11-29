package com.fetch.tv.core.recommendations

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import com.fetch.tv.MainActivity
import com.fetch.tv.domain.model.WatchProgress
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

// RestrictedApi is a lint false positive here: this class uses only tvprovider's public API
// (TvContractCompat.PreviewPrograms / WatchNextPrograms constants and the program Builders),
// but lint resolves those members to the @RestrictTo supertypes that declare them
// (PreviewProgramColumns, BaseProgram.Builder, BasePreviewProgram.Builder).
@SuppressLint("RestrictedApi")
@Singleton
class ProgramBuilder @Inject constructor(
    @ApplicationContext private val context: Context
) {

    fun watchNextId(progress: WatchProgress): String =
        watchNextId(progress.contentId, progress.season, progress.episode)

    /**
     * [isNewEpisode] marks a release alert: a newly aired episode of a show the user follows. If
     * it hasn't been started, it goes up as `WATCH_NEXT_TYPE_NEW` so the launcher labels it.
     */
    fun buildWatchNextProgram(progress: WatchProgress, isNewEpisode: Boolean = false): WatchNextProgram {
        val isMovie = progress.contentType == "movie"
        val programType = if (isMovie) {
            TvContractCompat.WatchNextPrograms.TYPE_MOVIE
        } else {
            TvContractCompat.WatchNextPrograms.TYPE_TV_EPISODE
        }

        val builder = WatchNextProgram.Builder()
            .setType(programType)
            .setWatchNextType(watchNextTypeFor(progress, isNewEpisode))
            .setTitle(progress.name)
            .setLastEngagementTimeUtcMillis(progress.lastWatched)
            .setInternalProviderId(watchNextId(progress))
            .setIntentUri(buildPlayUri(progress))

        builder.setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)

        val horizontalArt = progress.backdrop ?: progress.poster
        horizontalArt?.let {
            val uriWithCacheBuster = it.toUri().buildUpon()
                .appendQueryParameter("v", "horizontal_fix")
                .build()
            builder.setPosterArtUri(uriWithCacheBuster)
        }

        if (progress.duration > 0) {
            val positionMs = if (progress.position > 0) {
                progress.position.toInt()
            } else {
                (progress.progressPercent?.let { it / 100f * progress.duration }?.toLong() ?: 0L).toInt()
            }
            builder.setLastPlaybackPositionMillis(positionMs)
            builder.setDurationMillis(progress.duration.toInt())
        } else if ((progress.progressPercent ?: 0f) > 0f) {
            val progressPercent = progress.progressPercent ?: 0f
            val syntheticDuration = 100_000
            val syntheticPosition = (progressPercent / 100f * syntheticDuration).toInt()
            builder.setDurationMillis(syntheticDuration)
            builder.setLastPlaybackPositionMillis(syntheticPosition)
        }

        if (!isMovie) {
            progress.season?.let { builder.setSeasonNumber(it) }
            progress.episode?.let { builder.setEpisodeNumber(it) }
            progress.episodeTitle?.let { builder.setEpisodeTitle(it) }
        }

        return builder.build()
    }

    /**
     * Writes [program] under [internalId]. A row the user removed from the launcher stays in the
     * provider with `browsable = 0`; updating it would not bring it back, and Google's rules say
     * not to try, so such a row is left alone unless [replaceRemoved] is set (the user played the
     * title again in Fetch), in which case it is deleted and published fresh.
     *
     * Returns false when the row was left alone because the user removed it.
     */
    fun upsertWatchNextProgram(
        program: WatchNextProgram,
        internalId: String,
        replaceRemoved: Boolean = false
    ): Boolean {
        try {
            val existing = getAllWatchNextRows().firstOrNull { it.internalId == internalId }
            if (existing != null && !existing.browsable) {
                if (!replaceRemoved) return false
                context.contentResolver.delete(
                    TvContractCompat.buildWatchNextProgramUri(existing.rowId), null, null
                )
            }
            if (existing != null && existing.browsable) {
                val uri = TvContractCompat.buildWatchNextProgramUri(existing.rowId)
                context.contentResolver.update(uri, program.toContentValues(), null, null)
            } else {
                context.contentResolver.insert(
                    TvContractCompat.WatchNextPrograms.CONTENT_URI,
                    program.toContentValues()
                )
            }
        } catch (_: Exception) {
        }
        return true
    }

    fun removeWatchNextProgram(internalId: String) {
        try {
            getAllWatchNextRows()
                .filter { it.internalId == internalId }
                .forEach { deleteRow(it.rowId) }
        } catch (_: Exception) {
        }
    }

    /**
     * Removes every row for [contentId] (the title and any of its episodes), except
     * [exceptInternalId] when given. Returns the internal ids it removed.
     */
    fun removeWatchNextByContentId(contentId: String, exceptInternalId: String? = null): Set<String> {
        val removed = mutableSetOf<String>()
        try {
            getAllWatchNextRows()
                .filter { it.internalId != exceptInternalId && watchNextIdMatchesContentId(it.internalId, contentId) }
                .forEach { row ->
                    deleteRow(row.rowId)
                    removed += row.internalId
                }
        } catch (_: Exception) {
        }
        return removed
    }

    fun getAllWatchNextInternalIds(): Set<String> =
        getAllWatchNextRows().mapTo(mutableSetOf()) { it.internalId }

    /** Fetch's Watch Next rows, with whether each is still shown on the launcher. */
    fun getAllWatchNextRows(): List<WatchNextRow> {
        val result = mutableListOf<WatchNextRow>()
        try {
            val cursor = context.contentResolver.query(
                TvContractCompat.WatchNextPrograms.CONTENT_URI,
                arrayOf(
                    TvContractCompat.WatchNextPrograms._ID,
                    TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID,
                    TvContractCompat.WatchNextPrograms.COLUMN_BROWSABLE
                ),
                null, null, null
            )
            cursor?.use {
                val pkIdx = it.getColumnIndex(TvContractCompat.WatchNextPrograms._ID)
                val idIdx = it.getColumnIndex(TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID)
                val browsableIdx = it.getColumnIndex(TvContractCompat.WatchNextPrograms.COLUMN_BROWSABLE)
                if (pkIdx >= 0 && idIdx >= 0) {
                    while (it.moveToNext()) {
                        val providerId = it.getString(idIdx)
                        if (providerId?.startsWith("wn_") == true) {
                            // A missing or null column counts as browsable: only an explicit 0
                            // means the user removed the row.
                            val browsable = browsableIdx < 0 || it.isNull(browsableIdx) || it.getInt(browsableIdx) != 0
                            result += WatchNextRow(it.getLong(pkIdx), providerId, browsable)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    private fun deleteRow(rowId: Long) {
        context.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(rowId), null, null)
    }

    private fun buildPlayUri(progress: WatchProgress): Uri =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra("contentId", progress.contentId)
            putExtra("contentType", progress.contentType)
            putExtra("videoId", progress.videoId)
            putExtra("name", progress.name)
            putExtra("poster", progress.poster)
            putExtra("backdrop", progress.backdrop)
            putExtra("logo", progress.logo)
            progress.season?.let { putExtra("season", it) }
            progress.episode?.let { putExtra("episode", it) }
            progress.episodeTitle?.let { putExtra("episodeTitle", it) }
            putExtra("launchMode", "stream")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }.toUri(Intent.URI_INTENT_SCHEME).toUri()
}

/** One of Fetch's rows in the launcher's Watch Next provider. */
data class WatchNextRow(val rowId: Long, val internalId: String, val browsable: Boolean)

/**
 * The content ids of rows the user removed from the launcher (the system keeps them with
 * `browsable = 0`).
 */
internal fun removedWatchNextContentIds(rows: List<WatchNextRow>): Set<String> =
    rows.filter { !it.browsable }.mapNotNullTo(mutableSetOf()) { watchNextContentIdOf(it.internalId) }

/** The content id inside a [watchNextId]: `wn_<id>` or `wn_<id>_s<season>e<episode>`. */
internal fun watchNextContentIdOf(providerId: String): String? {
    if (!providerId.startsWith("wn_")) return null
    val body = providerId.removePrefix("wn_")
    val contentId = EPISODE_SUFFIX.find(body)?.let { body.substring(0, it.range.first) } ?: body
    return contentId.ifEmpty { null }
}

private val EPISODE_SUFFIX = Regex("_s\\d+e\\d+$")

internal fun watchNextId(contentId: String, season: Int?, episode: Int?): String =
    if (season != null && episode != null) "wn_${contentId}_s${season}e$episode" else "wn_$contentId"

/**
 * The launcher's label for a Watch Next program: `NEW` for an unstarted release alert, `NEXT` for
 * any other unstarted next episode, `CONTINUE` for anything already started.
 */
internal fun watchNextTypeFor(progress: WatchProgress, isNewEpisode: Boolean): Int = when {
    !isNextUpEpisode(progress) -> TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE
    isNewEpisode -> TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_NEW
    else -> TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_NEXT
}

/**
 * An episode with no playback on it yet: the next one after a finished episode. Google's Watch
 * Next rules publish these as `WATCH_NEXT_TYPE_NEXT` ("Next" on the launcher) rather than as a
 * title to continue. Anything already started keeps `WATCH_NEXT_TYPE_CONTINUE`.
 */
internal fun isNextUpEpisode(progress: WatchProgress): Boolean =
    progress.contentType != "movie" &&
        progress.season != null &&
        progress.episode != null &&
        progress.position <= 0L &&
        (progress.progressPercent ?: 0f) <= 0f

internal fun watchNextIdMatchesContentId(providerId: String?, contentId: String): Boolean {
    val baseId = "wn_$contentId"
    if (providerId == baseId) return true
    if (providerId?.startsWith("${baseId}_s") != true) return false

    val episodeSeparator = providerId.indexOf('e', startIndex = baseId.length + 2)
    return episodeSeparator > baseId.length + 2 &&
        episodeSeparator < providerId.lastIndex &&
        (baseId.length + 2 until episodeSeparator).all { providerId[it].isDigit() } &&
        (episodeSeparator + 1..providerId.lastIndex).all { providerId[it].isDigit() }
}
