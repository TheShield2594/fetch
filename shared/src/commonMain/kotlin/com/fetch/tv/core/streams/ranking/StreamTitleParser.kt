package com.fetch.tv.core.streams.ranking

import com.fetch.tv.core.util.SyncLock
import com.fetch.tv.domain.model.Stream

/**
 * Turns the free-form strings addons put in `name`, `title` and `description`
 * (plus `behaviorHints.filename` / `videoSize`) into a [StreamDescriptor].
 *
 * Addons format these very differently, so every rule here is tolerant: a token is
 * recognised whether it is separated by spaces, dots, dashes, brackets or emoji.
 */
object StreamTitleParser {
    private const val CACHE_SIZE = 2_048

    // Long lists are re-ranked on every addon emission and every card parses its stream again;
    // the text rarely changes, so parsing it once is enough.
    // Least recently used first: a hit moves to the end, and past CACHE_SIZE the first goes.
    private val cache = LinkedHashMap<String, StreamDescriptor>()
    private val cacheLock = SyncLock()

    private fun cached(text: String): StreamDescriptor? = cacheLock.withLock {
        cache.remove(text)?.also { cache[text] = it }
    }

    private fun remember(text: String, descriptor: StreamDescriptor) = cacheLock.withLock {
        cache.remove(text)
        cache[text] = descriptor
        if (cache.size > CACHE_SIZE) cache.remove(cache.keys.first())
    }

    fun parse(stream: Stream): StreamDescriptor {
        val text = listOfNotNull(
            stream.name,
            stream.title,
            stream.description,
            stream.behaviorHints?.filename
        ).joinToString("\n")
        val parsed = cached(text) ?: parse(text).also { descriptor -> remember(text, descriptor) }
        val structured = stream.clientResolve?.stream?.raw?.parsed
        return parsed.copy(
            sizeBytes = stream.behaviorHints?.videoSize?.takeIf { it > 0 } ?: parsed.sizeBytes,
            languages = parsed.languages + structured?.languages.orEmpty().mapNotNull(StreamLanguage::fromCode),
            releaseGroup = parsed.releaseGroup ?: structured?.group?.takeIf { it.isNotBlank() },
            // The addon's structured flag counts as much as a "[RD+]" or "[RD download]" in the title,
            // and wins over a marker when they disagree.
            isDebridCached = when (stream.clientResolve?.isCached) {
                true -> true
                false -> false
                null -> parsed.isDebridCached
            },
            // A bare torrent (an info hash and no playable link) is not a debrid link at all, so a
            // marker can't make it one waiting for a download: MediaFusion puts ⏳ on every P2P
            // result (#202), which would otherwise sink each one below Torrentio's same torrents.
            isDebridUncached = when (stream.clientResolve?.isCached) {
                true -> false
                false -> true
                null -> parsed.isDebridUncached && !stream.isTorrent()
            }
        )
    }

    fun parse(rawText: String): StreamDescriptor {
        if (rawText.isBlank()) return StreamDescriptor.Empty
        // Normalise separators so "DDP5.1.Atmos", "H.265" and "[RD+]" tokenise predictably.
        val text = rawText.replace('_', ' ')
        // Words in the film's own name ("Piranha 3D", "Cam", "The Italian Job") must not read as
        // release tags, so those tags are only looked for after the title.
        val tags = withoutTitles(text)
        val hdr = parseHdr(text)
        val uncached = DEBRID_UNCACHED.containsMatchIn(text)
        return StreamDescriptor(
            resolution = parseResolution(text),
            videoCodec = parseCodec(text),
            hdr = hdr,
            dolbyVisionProfile = if (HdrFormat.DOLBY_VISION in hdr) parseDolbyVisionProfile(text) else null,
            audio = parseAudio(text),
            hasAtmos = ATMOS.containsMatchIn(text) || ATMOS_DV.containsMatchIn(text),
            sizeBytes = parseSize(text),
            source = parseSource(text, tags),
            is3d = THREE_D.containsMatchIn(tags),
            bitDepth = parseBitDepth(text),
            isDebridCached = !uncached && DEBRID_CACHED.containsMatchIn(text),
            isDebridUncached = uncached,
            seeders = SEEDERS.find(text)?.groupValues?.get(1)?.toIntOrNull(),
            releaseGroup = parseReleaseGroup(rawText),
            languages = parseLanguages(text, tags)
        )
    }

    // ── Title ─────────────────────────────────────────────────────────────────

    // Where a release name's title ends: the year ("2010", "(2010)"), the episode ("S01E02",
    // "1x02") or the resolution, whichever comes first.
    private val TITLE_END = Regex(
        "(?<![A-Za-z0-9])(?:\\(?(?:19|20)\\d{2}\\)?|s\\d{1,2}[ .]?e\\d{1,4}|s\\d{1,2}|\\d{1,2}x\\d{2,3}|" +
            "(?:2160|1440|1080|720|576|480|360)[pi])(?![A-Za-z0-9])",
        RegexOption.IGNORE_CASE
    )
    private val BRACKETED = Regex("\\[[^\\]\n]*]|\\([^)\n]*\\)")

    /**
     * [text] with the title cut from every line that names a year, episode or resolution after it.
     * Bracketed tags before the title ("[ITA] Film 2010", "[HDCAM] Film 2024") are kept.
     */
    private fun withoutTitles(text: String): String = text.lineSequence().joinToString("\n") { line ->
        // A title can itself be a year ("1917", "2012"), so the first marker after the start counts.
        val end = TITLE_END.findAll(line).firstOrNull { it.range.first > 0 } ?: return@joinToString line
        val prefix = line.substring(0, end.range.first)
        BRACKETED.findAll(prefix).joinToString(" ") { it.value } + " " + line.substring(end.range.first)
    }

    // ── Resolution ────────────────────────────────────────────────────────────

    // A pixel height ("1440p") says what the file is; "4K" and "UHD" often name only the source
    // ("UHD BDRip 1440p"), so they count only when no height is given.
    private val RES_HEIGHT = Regex("(?<![A-Za-z0-9])(2160|1440|1080|720|576|480|360)[pi](?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
    private val RES_2160 = token("2160p?|4k|uhd")
    private val RES_1440 = token("1440p?|2k|qhd")
    private val RES_1080 = token("1080[pi]?|fhd|full ?hd")
    private val RES_720 = token("720p?|hd ?ready")
    private val RES_576 = token("576p?")
    private val RES_480 = token("480p?|sd|dvd ?rip")
    private val RES_360 = token("360p?")

    private fun parseResolution(text: String): StreamResolution {
        RES_HEIGHT.findAll(text).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull()?.let { height ->
            StreamResolution.entries.firstOrNull { it.height == height }?.let { return it }
        }
        return when {
            RES_2160.containsMatchIn(text) -> StreamResolution.UHD_2160
            RES_1440.containsMatchIn(text) -> StreamResolution.QHD_1440
            RES_1080.containsMatchIn(text) -> StreamResolution.FHD_1080
            RES_720.containsMatchIn(text) -> StreamResolution.HD_720
            RES_576.containsMatchIn(text) -> StreamResolution.SD_576
            RES_480.containsMatchIn(text) -> StreamResolution.SD_480
            RES_360.containsMatchIn(text) -> StreamResolution.SD_360
            else -> StreamResolution.UNKNOWN
        }
    }

    // ── Video ─────────────────────────────────────────────────────────────────

    private val AV1 = token("av1")
    private val HEVC = token("hevc|[hx] ?\\.?265|h265")
    private val AVC = token("avc|[hx] ?\\.?264|h264")
    private val VP9 = token("vp9")
    private val VC1 = token("vc-?1")
    private val MPEG2 = token("mpeg-?2")

    private fun parseCodec(text: String): VideoCodec = when {
        AV1.containsMatchIn(text) -> VideoCodec.AV1
        HEVC.containsMatchIn(text) -> VideoCodec.HEVC
        AVC.containsMatchIn(text) -> VideoCodec.AVC
        VP9.containsMatchIn(text) -> VideoCodec.VP9
        VC1.containsMatchIn(text) -> VideoCodec.VC1
        MPEG2.containsMatchIn(text) -> VideoCodec.MPEG2
        else -> VideoCodec.UNKNOWN
    }

    private val DOLBY_VISION = token("dv|dovi|dolby ?vision|dvhe(?:\\.\\d+)?|dvh1(?:\\.\\d+)?")
    private val HDR10_PLUS = token("hdr10\\+|hdr10plus|hdr10p|hdr\\+")
    private val HDR10 = token("hdr10|hdr")
    private val HLG = token("hlg")
    private val SDR = token("sdr")

    // Some file names glue the two Dolby tags together ("EAC3 AtmosDV HDR10").
    private val ATMOS_DV = token("atmos ?dv")

    private fun parseHdr(text: String): Set<HdrFormat> {
        val formats = linkedSetOf<HdrFormat>()
        if (DOLBY_VISION.containsMatchIn(text) || ATMOS_DV.containsMatchIn(text)) formats += HdrFormat.DOLBY_VISION
        if (HDR10_PLUS.containsMatchIn(text)) formats += HdrFormat.HDR10_PLUS
        if (HDR10.containsMatchIn(text.replace(HDR10_PLUS, " "))) formats += HdrFormat.HDR10
        if (HLG.containsMatchIn(text)) formats += HdrFormat.HLG
        if (formats.isEmpty() || SDR.containsMatchIn(text) && formats == setOf(HdrFormat.HDR10)) {
            return if (SDR.containsMatchIn(text)) emptySet() else formats
        }
        return formats
    }

    private val DV_PROFILE = Regex(
        "(?:dv|dovi|dolby ?vision)[ .\\-]*(?:p|profile|prof\\.?)[ .\\-]?0?([5789])(?:\\.\\d)?|" +
            "dvhe\\.0?([5789])|dvh1\\.0?([5789])|\\bp0?([5789])(?:\\.\\d)?[ .\\-]*(?:dv|dovi)\\b",
        RegexOption.IGNORE_CASE
    )
    private val DV_FEL = token("fel")

    private fun parseDolbyVisionProfile(text: String): Int? {
        DV_PROFILE.find(text)?.let { match ->
            return match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.toIntOrNull()
        }
        // A full-enhancement-layer release is profile 7 even when it doesn't say so.
        if (DV_FEL.containsMatchIn(text)) return 7
        return null
    }

    private val BIT_DEPTH = Regex("\\b(8|10|12)[ -]?bits?\\b", RegexOption.IGNORE_CASE)

    private fun parseBitDepth(text: String): Int? =
        BIT_DEPTH.find(text)?.groupValues?.get(1)?.toIntOrNull()

    private val THREE_D = token("3d|sbs|h-?sbs|half-?ou")

    // ── Audio ─────────────────────────────────────────────────────────────────

    // Audio tags are often glued to their channel layout ("DDP5.1", "TrueHD7.1").
    private const val LAYOUT = "(?:[1-7][ .]?[01])?"
    private val TRUEHD = token("true ?-?hd$LAYOUT")
    private val DTS_X = token("dts[ :.\\-]?x$LAYOUT")
    private val DTS_HD_MA = token("dts[ .\\-]?hd(?:[ .\\-]?ma)?$LAYOUT|dts[ .\\-]?ma$LAYOUT")
    private val DTS = token("dts$LAYOUT")
    private val EAC3 = token("e-?ac-?3$LAYOUT|ddp$LAYOUT|dd\\+$LAYOUT|dolby ?digital ?plus")
    private val AC3 = token("ac-?3$LAYOUT|dd$LAYOUT|dolby ?digital")
    private val FLAC = token("flac$LAYOUT")
    private val OPUS = token("opus$LAYOUT")
    private val AAC = token("aac(?:\\d\\.\\d)?")
    private val MP3 = token("mp3$LAYOUT")
    private val ATMOS = token("atmos")

    private fun parseAudio(text: String): Set<AudioFormat> {
        val formats = linkedSetOf<AudioFormat>()
        if (TRUEHD.containsMatchIn(text)) formats += AudioFormat.TRUEHD
        when {
            DTS_X.containsMatchIn(text) -> formats += AudioFormat.DTS_X
            DTS_HD_MA.containsMatchIn(text) -> formats += AudioFormat.DTS_HD_MA
            DTS.containsMatchIn(text) -> formats += AudioFormat.DTS
        }
        // "DDP5.1" also contains "DD"; only fall back to AC3 when no DD+ token was found.
        if (EAC3.containsMatchIn(text)) {
            formats += AudioFormat.EAC3
        } else if (AC3.containsMatchIn(text.replace(EAC3, " "))) {
            formats += AudioFormat.AC3
        }
        if (FLAC.containsMatchIn(text)) formats += AudioFormat.FLAC
        if (OPUS.containsMatchIn(text)) formats += AudioFormat.OPUS
        if (AAC.containsMatchIn(text)) formats += AudioFormat.AAC
        if (MP3.containsMatchIn(text)) formats += AudioFormat.MP3
        return formats
    }

    // ── Size ──────────────────────────────────────────────────────────────────

    private val SIZE = Regex("(\\d+(?:[.,]\\d+)?)\\s?(tb|gb|gib|mb|mib)\\b", RegexOption.IGNORE_CASE)

    private fun parseSize(text: String): Long? {
        // Addons that list both a file and a pack size put the file size first.
        return SIZE.findAll(text).mapNotNull { match ->
            val value = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return@mapNotNull null
            val multiplier = when (match.groupValues[2].lowercase()) {
                "tb" -> 1_099_511_627_776.0
                "gb", "gib" -> 1_073_741_824.0
                else -> 1_048_576.0
            }
            (value * multiplier).toLong()
        }.firstOrNull()
    }

    // ── Source ────────────────────────────────────────────────────────────────

    private val REMUX = token("remux|bd-?remux|uhd ?remux")
    // "BD" alone is how anime releases say BluRay ("[BD 1080p]", "BD1080p"); "UHDRip" is ripped from one.
    private val BLURAY = token("blu-?ray(?: ?rip)?|bd-?rip|brrip|bdmv|uhd ?bd|bd|uhd ?rip")
    private val BLURAY_GLUED = Regex("(?<![A-Za-z0-9])bd(?=\\d{3,4}p)", RegexOption.IGNORE_CASE)
    private val WEB_DL = token("web-?dl|web")
    private val WEBRIP = token("web-?rip")
    private val HDTV = token("hdtv|pdtv|dsr")
    private val DVD = token("dvd(?:rip|5|9)?")
    private val TELESYNC = Regex(
        "(?<![A-Za-z0-9])(?:telesync|telecine|hd-?ts|hd-?tc)(?![A-Za-z0-9])|(?<![A-Za-z0-9.])(?:TS|TC)(?![A-Za-z0-9])",
        RegexOption.IGNORE_CASE
    )
    private val CAM = token("cam|camrip|hdcam")

    private fun parseSource(text: String, tags: String = text): ReleaseSource = when {
        CAM.containsMatchIn(tags) -> ReleaseSource.CAM
        TELESYNC.containsMatchIn(tags) -> ReleaseSource.TELESYNC
        REMUX.containsMatchIn(text) -> ReleaseSource.REMUX
        BLURAY.containsMatchIn(text) || BLURAY_GLUED.containsMatchIn(text) -> ReleaseSource.BLURAY
        WEBRIP.containsMatchIn(text) -> ReleaseSource.WEBRIP
        WEB_DL.containsMatchIn(text) -> ReleaseSource.WEB_DL
        HDTV.containsMatchIn(text) -> ReleaseSource.HDTV
        DVD.containsMatchIn(text) -> ReleaseSource.DVD
        else -> ReleaseSource.UNKNOWN
    }

    // ── Languages ─────────────────────────────────────────────────────────────

    private val LANGUAGE_NAMES = StreamLanguage.entries.associateWith { language ->
        token(language.names.joinToString("|") { name -> name.split(' ').joinToString("[ .\\-]?") { Regex.escape(it) } })
    }

    // "Multi-Subs" names the subtitles, not a multi-language audio track.
    private val MULTI_SUBS = token("multi[ .\\-]?subs?")

    /** Flags count anywhere in [rawText]; names only in [tagText], the text after the title. */
    private fun parseLanguages(rawText: String, tagText: String = rawText): Set<StreamLanguage> {
        val names = tagText.replace(MULTI_SUBS, " ")
        return StreamLanguage.entries.filterTo(linkedSetOf()) { language ->
            language.flags.any { it in rawText } || LANGUAGE_NAMES.getValue(language).containsMatchIn(names)
        }
    }

    // ── Misc ──────────────────────────────────────────────────────────────────

    private val DEBRID_CACHED = Regex(
        "\\[(?:rd|ad|pm|tb|dl|ed|oc|pp)\\+]|\\b(?:rd|ad|pm|tb)\\+(?=\\W|$)|⚡|\\binstant\\b|\\bcached\\b",
        RegexOption.IGNORE_CASE
    )
    // How addons say a debrid link still has to be downloaded first: Torrentio's "[RD download]",
    // Comet's "[RD⬇️]", the ⏳ of MediaFusion and AIOStreams, or plain words.
    private val DEBRID_UNCACHED = Regex(
        "\\[(?:rd|ad|pm|tb|dl|ed|oc|pp)[ ]?(?:download|⬇)[^\\]]*]|⏳|⬇|\\b(?:not[ -]?cached|uncached)\\b",
        RegexOption.IGNORE_CASE
    )
    private val SEEDERS = Regex("(?:👤|seeders?:?|seeds?:?|\\bS:)\\s?(\\d{1,6})", RegexOption.IGNORE_CASE)
    // "-FGT", "-FGT.mkv", and a group followed by the uploader's tag: "x264-TrollUHD [RiCK]",
    // "x265-Qman[UTR].mkv", "-Tsundere-Raws (CR).mkv". The group may be dotted ("MP4-BEN.THE.MEN",
    // "x265-MeM.GP"), end in "-Raws" or hold an "&" ("-R&H"), and may carry a short all-caps
    // second word ("x265-MeM GP"), checked by isDashGroup (#202).
    private val RELEASE_GROUP = Regex(
        "-([\\p{L}\\p{N}][\\p{L}\\p{N}&]{1,14}(?:-Raws)?(?:\\.(?!(?:mkv|mp4|avi|ts|m2ts)\\b)\\p{L}{2,10}){0,3}" +
            "(?: \\p{Lu}{2,3})?)(?:\\s?[\\[(][^\\[\\]()]{1,20}[\\])])?(?:\\.(?:mkv|mp4|avi|ts|m2ts))?\\s*$"
    )

    // A dotted match that is a web address ("DUAL-WWW.BLUDV.COM"), not a group.
    private val WEB_ADDRESS = Regex("^www\\.|\\.(?:com|net|org|to|me|io|in)$", RegexOption.IGNORE_CASE)

    // The group as the closing word after the quality tags: "(1080p BluRay x265 Silence)",
    // "(2160p AMZN WEB-DL H265 SDR DDP 5.1 English - HONE)", "DTS x264 - TURG.mkv" (#202).
    private val CLOSING_PAREN_GROUP = Regex(
        "\\(([^()]*)\\s(?:-\\s)?([A-Z][\\p{L}\\p{N}_]{1,15})\\)(?:\\.(?:mkv|mp4|avi))?\\s*$"
    )
    private val CLOSING_DASH_GROUP = Regex(
        "^(.*)\\s-\\s([\\p{L}][\\p{L}\\p{N}_]{1,15})(?:\\s?\\[[^\\[\\]]{1,20}])?(?:\\.(?:mkv|mp4|avi))?\\s*$"
    )

    // Sites and trackers whose tag sits where a group would (#202): see isUploader.
    private val UPLOADERS = setOf(
        "protonmovies", "hdo", "hdolimpo", "mkvcinemas", "mkvanime", "telly", "hurtom", "toloka",
        "eztv", "eztvx", "tgx", "torrentgalaxy", "1337x"
    )

    // Closing words that describe the file rather than name who made it.
    private val NOT_A_GROUP = setOf(
        "hdr", "sdr", "dv", "dovi", "atmos", "remux", "hybrid", "imax", "dual", "multi", "uncut",
        "extended", "proper", "repack", "subs", "sub", "esub", "esubs", "msubs", "dub", "dubbed",
        "complete", "pilot", "final", "web", "bd", "uhd", "4k", "10bit", "8bit"
    )

    // The group alone in a closing bracket: "(… DTS-HD MA 5.1) [Prof].mkv", "[Dual Audio] [PMR].mkv".
    private val TRAILING_BRACKET_GROUP = Regex("^(.*)\\[([\\p{L}\\p{N}_]{2,15})](?:\\.(?:mkv|mp4|avi))?\\s*$")

    // An anime release's CRC ("[F02B9CEE]"), not a group.
    private val CRC = Regex("^[0-9A-Fa-f]{8}$")

    // Fansub and many Asian releases put the group first: "[SubsPlease] Show - 01 (1080p).mkv".
    private val LEADING_GROUP = Regex("^(?:📄\\s*)?\\[([A-Za-z0-9][A-Za-z0-9 ._-]{1,19})]")

    private fun parseReleaseGroup(text: String): String? {
        val lines = text.lineSequence().map { it.trim() }.toList()
        lines.firstNotNullOfOrNull { line ->
            RELEASE_GROUP.find(line)?.let { match ->
                match.groupValues[1].takeIf {
                    isDashGroup(it) && !continuesAudioTag(line, match.range.first, it) && !isUploader(it)
                }
            }
        }
            ?.let { return it }
        lines.mapNotNull { LEADING_GROUP.find(it)?.groupValues?.get(1)?.trim(' ', '.', '-', '_') }
            .firstOrNull { group -> group.any(Char::isLetter) && !looksLikeQualityTag(group) && !isUploader(group) }
            ?.let { return it }
        lines.firstNotNullOfOrNull { closingWordGroup(it)?.takeUnless(::isUploader) }?.let { return it }
        return lines.firstNotNullOfOrNull { trailingBracketGroup(it)?.takeUnless(::isUploader) }
    }

    /**
     * A site or tracker that tags what it uploads ("[ProtonMovies]", "- mkvCinemas", "[HDO]"), not the
     * group that made the release, so a release-group rule can't be steered by where it was posted.
     * Groups that upload under their own name (YTS, RARBG, QxR) are groups and stay out of this list.
     */
    private fun isUploader(name: String): Boolean = name.lowercase() in UPLOADERS

    private fun isDashGroup(group: String): Boolean {
        val first = group.substringBefore('.').substringBefore(' ')
        if (first.equals("dl", true) || first.equals("rip", true) || group.all(Char::isDigit)) return false
        // "MeM GP": the second word must not be a tag that merely follows the group ("-FGT EN").
        group.substringAfter(' ', "").takeIf { it.isNotEmpty() }?.let { if (!isGroupWord(it)) return false }
        // Dotted groups are new (#202): keep them away from web addresses and tag runs.
        return '.' !in group || !(WEB_ADDRESS.containsMatchIn(group) || looksLikeQualityTag(group))
    }

    // The word right before a dash: "DTS" in "DTS-HD MA".
    private val WORD_BEFORE = Regex("[\\p{L}\\p{N}]+$")

    private val AUDIO_TAGS by lazy { listOf(TRUEHD, DTS_X, DTS_HD_MA, DTS, EAC3, AC3, FLAC, OPUS, AAC, MP3, ATMOS) }

    /**
     * True when the "group" is the rest of an audio tag: a name ending "DTS-HD MA" would otherwise
     * read "HD MA" as its group. An audio tag that stops at the dash ("DTS-FGT") leaves the group.
     */
    private fun continuesAudioTag(line: String, dashAt: Int, group: String): Boolean {
        val before = WORD_BEFORE.find(line.substring(0, dashAt))?.value ?: return false
        val joined = "$before-$group"
        return AUDIO_TAGS.any { tag -> tag.findAll(joined).any { it.range.last >= before.length } }
    }

    /**
     * The group as the closing word of a release name whose earlier part already names its quality:
     * "(1080p BluRay x265 Silence)", "… 5.1 English - HONE)", "BluRay … x264 - TURG.mkv". Without
     * a resolution or codec before it, the word is more likely a title ("S01E01 - Pilot.mkv").
     */
    private fun closingWordGroup(line: String): String? {
        val match = CLOSING_PAREN_GROUP.find(line) ?: CLOSING_DASH_GROUP.find(line) ?: return null
        val (before, word) = match.destructured
        val describesQuality = RES_HEIGHT.containsMatchIn(before) || RES_2160.containsMatchIn(before) ||
            parseCodec(before) != VideoCodec.UNKNOWN
        return word.takeIf { describesQuality && isGroupWord(it) }
    }

    /**
     * The group as the last bracket of a name that already gives its quality: "(… 5.1) [Prof].mkv",
     * "x265 FLAC 2.0 Kira [SEV].mkv". The same place often holds a tag ("[Dual Audio]", "[ES-EN]",
     * "[EP01-04]", "[9.3 GB]", a CRC), so only a single word that isn't one counts, and only after
     * every other way of finding the group came up empty.
     */
    private fun trailingBracketGroup(line: String): String? {
        val (before, word) = TRAILING_BRACKET_GROUP.find(line)?.destructured ?: return null
        val describesQuality = RES_HEIGHT.containsMatchIn(before) || RES_2160.containsMatchIn(before) ||
            parseCodec(before) != VideoCodec.UNKNOWN
        return word.takeIf { describesQuality && !CRC.matches(it) && isGroupWord(it) }
    }

    /** A word that can name a group: not a quality, source, HDR, audio, language or subtitle tag. */
    private fun isGroupWord(word: String): Boolean =
        word.any(Char::isLetter) && word.lowercase() !in NOT_A_GROUP && !looksLikeQualityTag(word) &&
            parseSource(word) == ReleaseSource.UNKNOWN && parseHdr(word).isEmpty() &&
            StreamLanguage.fromCode(word) == null

    /** "[1080p]", "[BD]", "[Dual Audio]": a bracket that describes the file, not who made it. */
    private fun looksLikeQualityTag(tag: String): Boolean =
        RES_HEIGHT.containsMatchIn(tag) || RES_2160.containsMatchIn(tag) || BLURAY.containsMatchIn(tag) ||
            WEB_DL.containsMatchIn(tag) || WEBRIP.containsMatchIn(tag) || HDTV.containsMatchIn(tag) ||
            parseCodec(tag) != VideoCodec.UNKNOWN || parseAudio(tag).isNotEmpty() ||
            tag.equals("tv", true) || parseLanguages(tag).isNotEmpty()

    /** A case-insensitive pattern that must be bounded by non-alphanumerics on both sides. */
    private fun token(pattern: String): Regex =
        Regex("(?<![A-Za-z0-9])(?:$pattern)(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
}
