package com.fetch.desktop.data

import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.SavedLibraryItem
import com.fetch.tv.domain.model.WatchProgress
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Reads and writes one JSON file in [AppDirs.config], atomically. A missing or broken file reads as
 * [default]; the first save after a broken read keeps a copy of that file beside it.
 */
class JsonFile<T>(
    private val file: File,
    private val serializer: KSerializer<T>,
    private val default: () -> T
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    /** Whether the last [load] found a file it couldn't read. */
    @Volatile
    var unreadable = false
        private set

    /** Whether the broken file has its copy already, when the save after it failed. */
    private var copied = false

    fun load(): T {
        unreadable = false
        copied = false
        if (!file.exists()) return default()
        return try {
            json.decodeFromString(serializer, file.readText())
        } catch (_: Exception) {
            unreadable = true
            default()
        }
    }

    /**
     * Throws when the file can't be written, or a broken one can't be copied first. The broken file
     * stays where it is until the new one replaces it, so a failed save still reads as unreadable
     * at the next start rather than as a fresh profile.
     */
    fun save(value: T) {
        if (unreadable && !copied && file.exists()) {
            PrivateFiles.writeBytes(asideFile(), file.readBytes())
            copied = true
        }
        // Owner-only, written then renamed (some of these hold provider credentials).
        PrivateFiles.writeText(file, json.encodeToString(serializer, value))
        unreadable = false
    }

    /** `name.unreadable`, or the first free `name.unreadable-2`, `-3`…, so no earlier one is lost. */
    private fun asideFile(): File =
        generateSequence(1) { it + 1 }
            .map { File(file.absolutePath + ".unreadable" + if (it == 1) "" else "-$it") }
            .first { !it.exists() }
}

// --- Watch progress (Continue Watching) ---

fun progressFile(dir: File = AppDirs.config) =
    JsonFile(File(dir, "progress.json"), ProgressFile.serializer()) { ProgressFile() }

// --- Library ---

@Serializable
data class LibraryEntry(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val posterShape: String = "poster",
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val imdbRating: Float? = null,
    val genres: List<String> = emptyList(),
    val addonBaseUrl: String? = null,
    val addedAt: Long = 0L
) {
    fun toSaved() = SavedLibraryItem(
        id = id,
        type = type,
        name = name,
        poster = poster,
        posterShape = PosterShape.fromString(posterShape),
        background = background,
        description = description,
        releaseInfo = releaseInfo,
        imdbRating = imdbRating,
        genres = genres,
        addonBaseUrl = addonBaseUrl,
        logo = logo,
        addedAt = addedAt
    )

    fun toPreview(): MetaPreview = toSaved().toMetaPreview()

    companion object {
        fun from(preview: MetaPreview, addedAt: Long) = LibraryEntry(
            id = preview.id,
            type = preview.apiType,
            name = preview.name,
            poster = preview.poster,
            posterShape = preview.posterShape.name.lowercase(),
            background = preview.background,
            logo = preview.logo,
            description = preview.description,
            releaseInfo = preview.releaseInfo,
            imdbRating = preview.imdbRating,
            genres = preview.genres,
            addonBaseUrl = preview.sourceAddonBaseUrl,
            addedAt = addedAt
        )
    }
}

@Serializable
data class LibraryFile(val items: List<LibraryEntry> = emptyList())

fun libraryFile(dir: File = AppDirs.config) =
    JsonFile(File(dir, "library.json"), LibraryFile.serializer()) { LibraryFile() }

/** A [MetaPreview] good enough to open a title page from what Continue Watching saved. */
fun ProgressEntry.toPreview(): MetaPreview = MetaPreview(
    id = contentId,
    type = ContentType.fromString(contentType),
    rawType = contentType,
    name = name,
    poster = poster,
    posterShape = PosterShape.POSTER,
    background = backdrop,
    logo = logo,
    description = null,
    releaseInfo = null,
    imdbRating = null,
    genres = emptyList()
)
