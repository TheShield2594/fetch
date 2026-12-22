package com.fetch.tv.core.streams.ranking

/**
 * The Best match rules ([StreamRankingRules]) as rows a client without the Android TV's settings
 * screens can edit (the Apple TV), grouped and worded as the Android TV's Stream Selection.
 * Every change is a list of values: a switch's "true" or "false", a choice's one value, the ones
 * ticked (in order for an ordered list), or names typed.
 */
object RankingRuleRows {
    enum class Kind { TOGGLE, CHOICE, MULTI, TEXT }

    /** One choice: [label] in English, or the [language] tag whose name the client has in its own language. */
    class Option(val value: String, val label: String, val language: String? = null)

    class Row(
        val id: String,
        val kind: Kind,
        val title: String,
        val subtitle: String?,
        /** What's set now, as [with] takes it. */
        val values: List<String>,
        val options: List<Option> = emptyList(),
        /** The first value picked counts most. */
        val ordered: Boolean = false,
        val available: Boolean = true
    ) {
        val on: Boolean get() = kind == Kind.TOGGLE && values.firstOrNull() == TRUE
    }

    class Section(val title: String, val rows: List<Row>)

    private const val TRUE = "true"
    private const val DOLBY_VISION_WITHOUT_FALLBACK = 5

    private val RESOLUTIONS = listOf(
        StreamResolution.UHD_2160, StreamResolution.QHD_1440, StreamResolution.FHD_1080, StreamResolution.HD_720, StreamResolution.SD_480
    )
    private val CODECS = listOf(VideoCodec.HEVC, VideoCodec.AV1, VideoCodec.AVC)
    private val SIZES = listOf(null, 5.0, 10.0, 15.0, 25.0, 40.0, 60.0)
    private val MIN_SIZES = listOf(null, 0.5, 1.0, 2.0, 5.0, 10.0)
    private val LIMITS = listOf(0, 5, 10, 20, 50)

    fun sections(rules: StreamRankingRules): List<Section> = listOf(
        Section("Prefer", listOf(
            resolution("preferredResolution", "Preferred quality", "Higher qualities are still allowed, just ranked lower", rules.preferredResolution),
            Row("preferredCodecs", Kind.MULTI, "Preferred video codec", "Sources in these codecs rank higher, your first choice highest.",
                rules.preferredCodecs.map { it.name },
                (CODECS + rules.preferredCodecs.filter { it !in CODECS }).map { Option(it.name, it.label) }, ordered = true),
            toggle("preferHdr", "Prefer HDR", "HDR releases rank higher when this TV can show them", rules.preferHdr, available = !rules.excludeHdr),
            size("preferredMaxSizeGb", "Preferred file size", "Larger files are ranked lower", SIZES, rules.preferredMaxSizeGb),
            languages("preferredLanguages", "Preferred audio languages",
                "Releases that name these languages rank higher, first choice highest", rules.preferredLanguages, ordered = true),
            audio("preferredAudio", "Preferred audio formats", "First choice highest", rules.preferredAudio, ordered = true),
            text("preferredReleaseGroups", "Preferred release groups", "Includes groups you chose with Prefer this next time", rules.preferredReleaseGroups),
            text("preferredKeywords", "Preferred keywords", "Releases whose name contains one of these rank higher", rules.preferredKeywords),
            text("preferredAddons", "Preferred addons", "Includes addons you chose with Prefer this addon", rules.preferredAddons),
            toggle("preferCachedDebrid", "Prefer cached debrid results", "Cached files start instantly", rules.preferCachedDebrid),
            toggle("preferOwnLibrary", "Prefer my own library",
                "A file on your Jellyfin, Emby or Plex server beats anything streamed", rules.preferOwnLibrary),
        )),
        Section("Skip", listOf(
            toggle("excludeCamAndTelesync", "Never auto-play CAM or telesync", null, rules.excludeCamAndTelesync),
            toggle("dropUndecodable", "Skip streams this device can’t decode",
                "Based on the decoders, HDR formats and resolution this device reports", rules.dropUndecodable),
            // Skipping all of Dolby Vision covers profile 5 too.
            toggle("excludeDolbyVision5", "Skip Dolby Vision profile 5",
                "Profile 5 has no HDR10 fallback. It is always skipped when this TV can’t display it",
                rules.excludeDolbyVision || DOLBY_VISION_WITHOUT_FALLBACK in rules.excludedDolbyVisionProfiles, available = !rules.excludeDolbyVision),
            toggle("excludeDolbyVision", "Skip Dolby Vision", "Never auto-play a Dolby Vision release, whatever its profile", rules.excludeDolbyVision),
            toggle("excludeHdr", "Skip HDR", "Never auto-play HDR releases", rules.excludeHdr),
            toggle("exclude3d", "Skip 3D", null, rules.exclude3d),
            languages("excludedLanguages", "Skip audio languages",
                "Releases only in these languages are never auto-played", rules.excludedLanguages),
            Row("excludedSources", Kind.MULTI, "Skip release types", null, rules.excludedSources.map { it.name },
                ReleaseSource.entries.filter { it != ReleaseSource.UNKNOWN }.map { Option(it.name, it.label) }),
            audio("excludedAudio", "Skip audio formats", "Releases with only these audio formats are never auto-played", rules.excludedAudio),
            text("excludedReleaseGroups", "Skip release groups", null, rules.excludedReleaseGroups),
            text("excludedKeywords", "Skip keywords",
                "Releases whose name contains one of these are never auto-played, for example HC or KORSUB", rules.excludedKeywords),
        )),
        Section("Limits", listOf(
            resolution("maxResolution", "Maximum quality", null, rules.maxResolution),
            size("maxSizeGb", "Maximum file size", "Larger files are never auto-played", SIZES, rules.maxSizeGb),
            size("minSizeGb", "Minimum file size", "Smaller files are never auto-played", MIN_SIZES, rules.minSizeGb),
            languages("requiredLanguages", "Only these audio languages",
                "A release that names its languages must include one of these", rules.requiredLanguages),
            limit("maxResults", "Results to keep", "The rest move to Other sources", rules.maxResults),
            limit("maxPerResolution", "Results per resolution",
                "How many sources of each resolution to keep; the rest move to Other sources", rules.maxPerResolution),
        )),
    )

    /** [rules] with the row [id] set to [values]; as they were for a row or value that isn't one. */
    fun with(rules: StreamRankingRules, id: String, values: List<String>): StreamRankingRules {
        val on = values.firstOrNull() == TRUE
        val first = values.firstOrNull().orEmpty()
        val gb = first.toDoubleOrNull()?.takeIf { it > 0 }
        val count = first.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val names = values.flatMap { it.split('\n', ',') }.map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
        return when (id) {
            "preferredResolution" -> StreamResolution.entries.named(first)?.let { rules.copy(preferredResolution = it) } ?: rules
            "maxResolution" -> StreamResolution.entries.named(first)?.let { rules.copy(maxResolution = it) } ?: rules
            "preferredCodecs" -> rules.copy(preferredCodecs = values.mapNotNull { VideoCodec.entries.named(it) }.distinct())
            "preferHdr" -> rules.copy(preferHdr = on)
            "preferredMaxSizeGb" -> rules.copy(preferredMaxSizeGb = gb)
            "maxSizeGb" -> rules.copy(maxSizeGb = gb)
            "minSizeGb" -> rules.copy(minSizeGb = gb)
            "preferredLanguages" -> rules.copy(preferredLanguages = languages(values))
            "excludedLanguages" -> rules.copy(excludedLanguages = languages(values).toSet())
            "requiredLanguages" -> rules.copy(requiredLanguages = languages(values).toSet())
            "preferredAudio" -> rules.copy(preferredAudio = audio(values))
            "excludedAudio" -> rules.copy(excludedAudio = audio(values).toSet())
            "excludedSources" -> rules.copy(excludedSources = values.mapNotNull { ReleaseSource.entries.named(it) }.toSet())
            "preferredReleaseGroups" -> rules.copy(preferredReleaseGroups = names)
            "excludedReleaseGroups" -> rules.copy(excludedReleaseGroups = names)
            "preferredKeywords" -> rules.copy(preferredKeywords = names)
            "excludedKeywords" -> rules.copy(excludedKeywords = names)
            "preferredAddons" -> rules.copy(preferredAddons = names)
            "preferCachedDebrid" -> rules.copy(preferCachedDebrid = on)
            "preferOwnLibrary" -> rules.copy(preferOwnLibrary = on)
            "excludeCamAndTelesync" -> rules.copy(excludeCamAndTelesync = on)
            "dropUndecodable" -> rules.copy(dropUndecodable = on)
            "excludeDolbyVision5" -> rules.copy(
                excludedDolbyVisionProfiles = if (on) rules.excludedDolbyVisionProfiles + DOLBY_VISION_WITHOUT_FALLBACK
                else rules.excludedDolbyVisionProfiles - DOLBY_VISION_WITHOUT_FALLBACK
            )
            "excludeDolbyVision" -> rules.copy(excludeDolbyVision = on)
            "excludeHdr" -> rules.copy(excludeHdr = on)
            "exclude3d" -> rules.copy(exclude3d = on)
            "maxResults" -> rules.copy(maxResults = count)
            "maxPerResolution" -> rules.copy(maxPerResolution = count)
            else -> rules
        }
    }

    /** What the rules contradict each other on, in the Android TV's words; none is fixed silently. */
    fun conflicts(rules: StreamRankingRules): List<String> = buildList {
        val max = rules.maxResolution
        if (rules.preferredResolution != StreamResolution.UNKNOWN && max != StreamResolution.UNKNOWN && rules.preferredResolution.height > max.height) {
            add("Preferred quality is above the maximum quality, so it is never reached.")
        }
        val maxSize = rules.maxSizeGb ?: return@buildList
        if ((rules.minSizeGb ?: 0.0) > maxSize) add("The minimum file size is above the maximum file size, so no file can match.")
        if ((rules.preferredMaxSizeGb ?: 0.0) > maxSize) add("Preferred file size is above the maximum file size.")
    }

    private fun toggle(id: String, title: String, subtitle: String?, on: Boolean, available: Boolean = true) =
        Row(id, Kind.TOGGLE, title, subtitle, listOf(on.toString()), available = available)

    private fun text(id: String, title: String, subtitle: String?, values: List<String>) = Row(id, Kind.TEXT, title, subtitle, values)

    /** The choices with the stored value added when it isn't one (576p, or a size set on the desktop). */
    private fun <T> List<T>.withStored(stored: T): List<T> = if (stored in this) this else this + stored

    private fun resolution(id: String, title: String, subtitle: String?, value: StreamResolution) =
        Row(id, Kind.CHOICE, title, subtitle, listOf(value.name), RESOLUTIONS.withStored(value).map { Option(it.name, it.label.ifEmpty { "Any" }) })

    private fun size(id: String, title: String, subtitle: String, choices: List<Double?>, value: Double?) =
        Row(id, Kind.CHOICE, title, subtitle, listOf(value?.toString().orEmpty()), choices.withStored(value).map { gb ->
            Option(gb?.toString().orEmpty(), when {
                gb == null -> "No limit"
                gb < 1.0 -> "${(gb * 1024).toInt()} MB"
                gb == gb.toInt().toDouble() -> "${gb.toInt()} GB"
                else -> "$gb GB"
            })
        })

    private fun limit(id: String, title: String, subtitle: String, value: Int) =
        Row(id, Kind.CHOICE, title, subtitle, listOf(value.coerceAtLeast(0).toString()),
            LIMITS.withStored(value.coerceAtLeast(0)).map { Option(it.toString(), if (it == 0) "No limit" else it.toString()) })

    private fun languages(id: String, title: String, subtitle: String, values: Collection<StreamLanguage>, ordered: Boolean = false) =
        Row(id, Kind.MULTI, title, subtitle, values.map { it.name }, StreamLanguage.entries.map {
            // "Latino" in release names is Latin American Spanish dubbing.
            Option(it.name, it.label, when (it) {
                StreamLanguage.MULTI -> null
                StreamLanguage.LATINO -> "es-419"
                else -> it.code
            })
        }, ordered)

    private fun audio(id: String, title: String, subtitle: String, values: Collection<AudioFormat>, ordered: Boolean = false) =
        Row(id, Kind.MULTI, title, subtitle, values.map { it.name }, AudioFormat.entries.map { Option(it.name, it.label) }, ordered)

    private fun languages(values: List<String>) = values.mapNotNull { StreamLanguage.entries.named(it) }.distinct()
    private fun audio(values: List<String>) = values.mapNotNull { AudioFormat.entries.named(it) }.distinct()
    private fun <E : Enum<E>> List<E>.named(name: String): E? = firstOrNull { it.name == name }
}
