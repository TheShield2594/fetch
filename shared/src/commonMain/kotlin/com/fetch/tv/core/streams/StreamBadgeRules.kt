package com.fetch.tv.core.streams

import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.StreamBadge
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.json.JsonPrimitive

const val STREAM_BADGE_IMPORT_LIMIT = 3

/**
 * The most one parsed badge import may take up once stored. The imports travel inside the
 * profile's settings document, which the website caps at 768 KB, so three of these, measured as
 * escaped into that document's string value, leave room for every other setting (#1030). Real
 * packs are a few tens of KB.
 */
const val STREAM_BADGE_IMPORT_MAX_STORED_BYTES = 160 * 1024

@Serializable
data class StreamBadgeRules(
    val imports: List<StreamBadgeImport> = emptyList()
) {
    val hasImport: Boolean
        get() = imports.isNotEmpty()

    val activeImport: StreamBadgeImport?
        get() = imports.firstOrNull { it.isActive } ?: imports.firstOrNull()

    val enabledFilterCount: Int
        get() = activeImport?.enabledFilterCount ?: 0

    fun normalized(): StreamBadgeRules {
        val normalizedImports = mutableListOf<StreamBadgeImport>()
        imports.forEach { import ->
            val normalizedUrl = import.sourceUrl.trim()
            if (normalizedUrl.isBlank() || import.filters.isEmpty()) return@forEach
            val normalizedImport = import.copy(sourceUrl = normalizedUrl)
            val existingIndex = normalizedImports.indexOfFirst { it.sourceUrl.equals(normalizedUrl, ignoreCase = true) }
            if (existingIndex >= 0) {
                normalizedImports[existingIndex] = normalizedImport
            } else if (normalizedImports.size < STREAM_BADGE_IMPORT_LIMIT) {
                normalizedImports += normalizedImport
            }
        }
        if (normalizedImports.isEmpty()) return copy(imports = emptyList())
        val activeIndex = normalizedImports.indexOfFirst { it.isActive }.takeIf { it >= 0 } ?: 0
        return copy(
            imports = normalizedImports.mapIndexed { index, import ->
                import.copy(isActive = index == activeIndex)
            }
        )
    }

    fun upsert(import: StreamBadgeImport, activate: Boolean = true): StreamBadgeRules {
        val normalizedUrl = import.sourceUrl.trim()
        if (normalizedUrl.isBlank()) return normalized()
        val normalizedImport = import.copy(sourceUrl = normalizedUrl, isActive = activate)
        val replaced = imports.map { existing ->
            if (existing.sourceUrl.equals(normalizedUrl, ignoreCase = true)) normalizedImport else existing
        }
        val nextImports = if (imports.any { it.sourceUrl.equals(normalizedUrl, ignoreCase = true) }) {
            replaced
        } else {
            imports + normalizedImport
        }
        val activeImports = if (activate) {
            nextImports.map { existing ->
                existing.copy(isActive = existing.sourceUrl.equals(normalizedUrl, ignoreCase = true))
            }
        } else {
            nextImports
        }
        return copy(imports = activeImports).normalized()
    }

    fun setActiveSource(sourceUrl: String): StreamBadgeRules {
        val normalizedUrl = sourceUrl.trim()
        if (normalizedUrl.isBlank() || imports.none { it.sourceUrl.equals(normalizedUrl, ignoreCase = true) }) {
            return normalized()
        }
        return copy(
            imports = imports.map { import ->
                import.copy(isActive = import.sourceUrl.equals(normalizedUrl, ignoreCase = true))
            }
        ).normalized()
    }

    fun removeSource(sourceUrl: String): StreamBadgeRules =
        copy(imports = imports.filterNot { it.sourceUrl.equals(sourceUrl.trim(), ignoreCase = true) }).normalized()

    override fun toString(): String =
        "StreamBadgeRules(imports=${imports.size}, activeFilters=$enabledFilterCount, groups=${imports.sumOf { it.groups.size }})"
}

@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class StreamBadgeImport(
    val sourceUrl: String = "",
    val filters: List<StreamBadgeFilter> = emptyList(),
    val groups: List<StreamBadgeGroup> = emptyList(),
    @EncodeDefault
    @SerialName("isActive")
    @JsonNames("active")
    val isActive: Boolean = true
) {
    val enabledFilterCount: Int
        get() = filters.count { it.isEnabled }

    override fun toString(): String =
        "StreamBadgeImport(sourceUrl=$sourceUrl, filters=${filters.size}, groups=${groups.size}, isActive=$isActive)"
}

@Serializable
data class StreamBadgeFilter(
    val id: String = "",
    val groupId: String = "",
    val name: String = "",
    val pattern: String = "",
    val imageURL: String = "",
    val isEnabled: Boolean = true,
    val tagColor: String = "",
    val tagStyle: String = "",
    val textColor: String = "",
    val borderColor: String = ""
)

@Serializable
data class StreamBadgeGroup(
    val id: String = "",
    val name: String = "",
    val color: String = "",
    val isExpanded: Boolean = true
)

sealed interface StreamBadgeImportResult {
    data class Success(val rules: StreamBadgeRules) : StreamBadgeImportResult
    data class Error(val message: String) : StreamBadgeImportResult
}

object StreamBadgeRulesParser {
    /**
     * [filters] less those the matcher would never compile: past [RegexGuard.MAX_BADGE_FILTERS]
     * enabled ones, and disabled ones beyond that many in all, so a run of disabled filters
     * never pushes an enabled one out. Order is kept.
     */
    internal fun keepCompilable(filters: List<StreamBadgeFilter>): List<StreamBadgeFilter> {
        var enabled = 0
        val kept = ArrayList<StreamBadgeFilter>(minOf(filters.size, RegexGuard.MAX_BADGE_FILTERS))
        for (filter in filters) {
            if (filter.isEnabled) {
                if (enabled >= RegexGuard.MAX_BADGE_FILTERS) continue
                enabled++
                kept += filter
            } else if (kept.size < RegexGuard.MAX_BADGE_FILTERS) {
                kept += filter
            }
        }
        return kept
    }

    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun parse(sourceUrl: String, payload: String): StreamBadgeImport {
        val decoded = try {
            json.decodeFromString<StreamBadgePayload>(payload)
        } catch (error: SerializationException) {
            throw IllegalArgumentException("Invalid badge JSON: ${error.message.orEmpty()}")
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid badge JSON: ${error.message.orEmpty()}")
        }

        val filters = decoded.filters.mapNotNull { filter ->
            val name = filter.name.orEmpty().trim()
            val pattern = filter.pattern.orEmpty().trim()
            if (name.isBlank() || pattern.isBlank()) {
                return@mapNotNull null
            }

            StreamBadgeFilter(
                id = filter.id.orEmpty(),
                groupId = filter.groupId.orEmpty(),
                name = name,
                pattern = pattern,
                imageURL = filter.imageURL.orEmpty(),
                isEnabled = filter.isEnabled ?: true,
                tagColor = filter.tagColor.orEmpty(),
                tagStyle = filter.tagStyle.orEmpty(),
                textColor = filter.textColor.orEmpty(),
                borderColor = filter.borderColor.orEmpty()
            )
        }

        if (filters.isEmpty()) {
            throw IllegalArgumentException("Badge import did not contain any usable filters.")
        }

        val groups = decoded.groups.map { group ->
            StreamBadgeGroup(
                id = group.id.orEmpty(),
                name = group.name.orEmpty(),
                color = group.color.orEmpty(),
                isExpanded = group.isExpanded ?: true
            )
        }

        val import = StreamBadgeImport(
            sourceUrl = sourceUrl.trim(),
            filters = keepCompilable(filters),
            groups = groups
        )
        // Measured as the settings document holds it: the import's JSON escaped once more into a
        // string value, which can double a pattern dense in quotes and backslashes (#1030).
        val encoded = json.encodeToString(StreamBadgeImport.serializer(), import)
        val storedBytes = JsonPrimitive(encoded).toString().encodeToByteArray().size
        if (storedBytes > STREAM_BADGE_IMPORT_MAX_STORED_BYTES) {
            throw IllegalArgumentException(
                "This badge pack is too large to sync (${storedBytes / 1024} KB; " +
                    "the most is ${STREAM_BADGE_IMPORT_MAX_STORED_BYTES / 1024} KB)."
            )
        }
        return import
    }
}

object StreamBadgeMatcher {
    fun compile(rules: StreamBadgeRules): List<CompiledStreamBadgeFilter> {
        if (!rules.hasImport) return emptyList()
        // Lazily, so the cap stops compiling at MAX_BADGE_FILTERS rather than compiling every
        // filter of a huge import and then throwing most of them away.
        return rules.normalized().imports.asSequence().filter { it.isActive }.flatMap { import ->
            import.filters.asSequence().mapNotNull { filter ->
                if (!filter.isEnabled || filter.name.isBlank() || filter.pattern.isBlank()) {
                    return@mapNotNull null
                }
                // Third-party patterns are compiled for linear-time matching (see RegexGuard), so
                // none can stall matching however it is written. One that needs syntax RE2 lacks
                // (lookaround, backreferences) is skipped, as an invalid one always was.
                val pattern = RegexGuard.compile(filter.pattern) ?: return@mapNotNull null
                CompiledStreamBadgeFilter(
                    name = filter.name,
                    badge = StreamBadge(
                        name = filter.name,
                        imageURL = filter.imageURL,
                        tagColor = filter.tagColor,
                        tagStyle = filter.tagStyle,
                        textColor = filter.textColor,
                        borderColor = filter.borderColor
                    ),
                    pattern = pattern,
                    // Extract a short literal hint from the pattern for fast pre-screening.
                    // If the candidate doesn't contain this literal (case-insensitive),
                    // we skip the expensive regex entirely.
                    literalHint = extractLiteralHint(filter.pattern)
                )
            }
        }.take(RegexGuard.MAX_BADGE_FILTERS).toList()
    }

    private fun extractLiteralHint(pattern: String): String? {
        // ASCII only: lowercase() can change a non-ASCII string's length ("İ" becomes "i̇"),
        // while the pre-screen compares one char at a time, so a hint could miss a real match.
        if (pattern.any { it.code >= 128 }) return null
        // For simple patterns without regex metacharacters, use the whole thing.
        val metaChars = "\\[](){}*+?|^$."
        if (pattern.length >= 2 && pattern.none { it in metaChars }) {
            return pattern.lowercase()
        }
        if ('|' in pattern) return null
        val stripped = pattern
            .replace("\\b", "")
            .replace("(?i)", "")
            .replace("(?:", "")
            .replace("(", "")
            .replace(")", "")
        if (stripped.length >= 2 && stripped.none { it in metaChars }) {
            return stripped.lowercase()
        }
        return null
    }

    fun matchedNames(stream: Stream, rules: StreamBadgeRules): List<String> =
        matchedNames(stream, compile(rules))

    fun matchedNames(stream: Stream, filters: List<CompiledStreamBadgeFilter>): List<String> {
        return matchedBadges(stream, filters).map { it.name }
    }

    fun matchedBadges(stream: Stream, filters: List<CompiledStreamBadgeFilter>): List<StreamBadge> {
        if (filters.isEmpty()) return emptyList()
        val candidates = badgeMatchCandidates(stream)
        if (candidates.isEmpty()) return emptyList()

        val matched = linkedMapOf<String, StreamBadge>()
        // Each filter is tried against the candidates until one matches.
        filters.forEach { filter ->
            if (matchesAnyCandidateReusable(filter, candidates)) {
                val key = filter.badge.dedupeKey()
                if (key !in matched) matched[key] = filter.badge
            }
        }
        return matched.values.toList()
    }

    fun matchedBadgesPooled(
        stream: Stream,
        filters: List<CompiledStreamBadgeFilter>,
        pool: HashMap<String, StreamBadge>
    ): List<StreamBadge> {
        if (filters.isEmpty()) return emptyList()
        val candidates = badgeMatchCandidates(stream)
        if (candidates.isEmpty()) return emptyList()

        // Fast path: collect matches without allocating a map when possible.
        var firstMatch: StreamBadge? = null
        var matched: LinkedHashMap<String, StreamBadge>? = null

        filters.forEach { filter ->
            if (matchesAnyCandidateReusable(filter, candidates)) {
                val key = filter.badge.dedupeKey()
                val pooled = pool.getOrPut(key) { filter.badge }
                when {
                    firstMatch == null && matched == null -> {
                        firstMatch = pooled
                    }
                    matched == null -> {
                        // Second match — promote to map.
                        val firstKey = firstMatch!!.dedupeKey()
                        if (key == firstKey) return@forEach // duplicate
                        matched = LinkedHashMap<String, StreamBadge>(4).also {
                            it[firstKey] = firstMatch!!
                            it[key] = pooled
                        }
                    }
                    else -> {
                        val badges = matched!!
                        if (key !in badges) badges[key] = pooled
                    }
                }
            }
        }

        return when {
            matched != null -> matched!!.values.toList()
            firstMatch != null -> listOf(firstMatch!!)
            else -> emptyList()
        }
    }

    private fun matchesAnyCandidateReusable(
        filter: CompiledStreamBadgeFilter,
        candidates: List<String>
    ): Boolean {
        val hint = filter.literalHint
        for (candidate in candidates) {
            // Fast pre-screen: skip regex if the literal hint isn't present.
            if (hint != null && !containsIgnoreCase(candidate, hint)) continue
            if (filter.pattern.containsMatchIn(candidate)) return true
        }
        return false
    }

    /**
     * Case-insensitive contains check without allocating a lowercase copy.
     * Scans for [hint] (already lowercase) within [text] using char-by-char comparison.
     */
    private fun containsIgnoreCase(text: String, hint: String): Boolean {
        val hintLen = hint.length
        val textLen = text.length
        if (hintLen > textLen) return false
        val limit = textLen - hintLen
        outer@ for (i in 0..limit) {
            for (j in 0 until hintLen) {
                val tc = text[i + j].lowercaseChar()
                if (tc != hint[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun badgeMatchCandidates(stream: Stream): List<String> {
        val resolve = stream.clientResolve
        val raw = resolve?.stream?.raw
        val parsed = raw?.parsed
        val candidates = listOfNotNull(
            raw?.filename,
            resolve?.filename,
            stream.behaviorHints?.filename,
            raw?.torrentName,
            resolve?.torrentName,
            stream.name,
            stream.title,
            stream.description,
            parsed?.rawTitle,
            parsed?.parsedTitle,
            parsed?.resolution,
            parsed?.quality,
            parsed?.codec,
            parsed?.edition,
            parsed?.audio?.joinToString(" "),
            parsed?.channels?.joinToString(" "),
            parsed?.hdr?.joinToString(" "),
            parsed?.group,
            stream.addonName
        )
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        return if (candidates.size <= 1) {
            candidates
        } else {
            candidates + candidates.joinToString(" ")
        }
    }
}

class CompiledStreamBadgeFilter(
    val name: String,
    val badge: StreamBadge,
    /** Linear-time and thread-safe, so matching can run on any dispatcher thread. */
    val pattern: SafeRegex,
    val literalHint: String?
)

fun StreamBadge.dedupeKey(): String =
    imageURL.takeIf { it.isNotBlank() } ?: name

@Serializable
private data class StreamBadgePayload(
    val filters: List<StreamBadgeFilterPayload> = emptyList(),
    val groups: List<StreamBadgeGroupPayload> = emptyList()
)

@Serializable
private data class StreamBadgeFilterPayload(
    val id: String? = null,
    val groupId: String? = null,
    val name: String? = null,
    val pattern: String? = null,
    val imageURL: String? = null,
    val isEnabled: Boolean? = null,
    val tagColor: String? = null,
    val tagStyle: String? = null,
    val textColor: String? = null,
    val borderColor: String? = null,
    val type: String? = null
)

@Serializable
private data class StreamBadgeGroupPayload(
    val id: String? = null,
    val name: String? = null,
    val color: String? = null,
    val isExpanded: Boolean? = null
)
