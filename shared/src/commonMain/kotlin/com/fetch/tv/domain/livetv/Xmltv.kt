package com.fetch.tv.domain.livetv

/** A channel in an XMLTV file: its `id` (what playlists call `tvg-id`) and its display names. */
data class XmltvChannel(val id: String, val names: List<String>)

/** A programme in an XMLTV file, in epoch milliseconds. */
data class XmltvProgramme(
    val channelId: String,
    val title: String,
    val subTitle: String?,
    val startMs: Long,
    val endMs: Long,
    val description: String? = null,
    /** Its `<category>` values ("Sports", "Football"), for Live Now. */
    val categories: List<String> = emptyList(),
    /** It has `<previously-shown>`: a repeat. */
    val previouslyShown: Boolean = false,
    /** Its first usable `<icon src>` (#1676). */
    val icon: String? = null
) {
    /** As the guide shows it, for [channelKey]: the title, then the episode's own title. */
    fun toProgramme(channelKey: String): LiveProgramme = LiveProgramme(
        channelKey = channelKey,
        title = subTitle?.let { "$title: $it" } ?: title,
        startMs = startMs,
        endMs = endMs,
        description = description,
        categories = categories,
        previouslyShown = previouslyShown,
        image = icon
    )
}

/**
 * An XMLTV guide, the format IPTV providers publish their EPG in, as the Android TV reads one for
 * an addon. Only the programmes inside the window it was read for are kept, so a week-long file
 * doesn't stay in memory.
 */
class XmltvGuide(
    val channels: List<XmltvChannel>,
    /** By channel id, sorted by start. */
    val programmes: Map<String, List<XmltvProgramme>>
) {
    private val byId: Map<String, XmltvChannel> = channels.associateBy { it.id }
    private val byNormalizedId: Map<String, String> = channels.associate { normalize(it.id) to it.id }
    private val byName: Map<String, String> = buildMap {
        // The first channel to use a name keeps it, as players read playlists top down.
        channels.forEach { channel -> channel.names.forEach { name -> normalize(name).let { if (it !in this) put(it, channel.id) } } }
    }

    /**
     * The guide channel for a channel of an addon: by its `tvg-id` (exactly, then ignoring case
     * and punctuation), then by its id or the part after the addon's prefix, then by its name
     * against the guide's display names. Null when nothing matches.
     */
    fun match(tvgId: String?, channelId: String, name: String): String? {
        val ids = listOfNotNull(tvgId, channelId, channelId.substringAfterLast(':'))
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        ids.firstOrNull { it in byId }?.let { return it }
        ids.firstNotNullOfOrNull { byNormalizedId[normalize(it)] }?.let { return it }
        val key = normalize(name)
        if (key.isEmpty()) return null
        return byName[key] ?: byNormalizedId[key]
    }

    fun programmesFor(channelId: String): List<XmltvProgramme> = programmes[channelId].orEmpty()

    companion object {
        /** Lower case, letters and digits only: "BBC One HD" and "bbc-one hd" compare equal. */
        fun normalize(value: String): String = value.lowercase().filter { it.isLetterOrDigit() }
    }
}

/**
 * Reads XMLTV text with a plain scan (no regular expressions, no XML library, so it runs the same
 * on every platform). It reads the `channel` and `programme` elements and the few children the
 * guide shows; anything else is passed over. A malformed element is skipped, not fatal.
 */
object XmltvParser {
    /** The most channels read from one file; a provider's whole world list isn't one addon's. */
    const val MAX_CHANNELS = 20_000

    /**
     * The programmes in [text] that overlap [fromMs] to [toMs], with its channels. Throws
     * [IllegalArgumentException] when [text] isn't an XMLTV document.
     */
    fun parse(text: String, fromMs: Long, toMs: Long): XmltvGuide {
        val channels = mutableListOf<XmltvChannel>()
        val programmes = HashMap<String, MutableList<XmltvProgramme>>()
        var sawRoot = false
        var i = 0
        while (true) {
            val open = text.indexOf('<', i)
            if (open < 0 || open + 1 >= text.length) break
            when {
                text.startsWith("<!--", open) -> { i = after(text, "-->", open + 4); continue }
                text.startsWith("<![CDATA[", open) -> { i = after(text, "]]>", open + 9); continue }
                text[open + 1] == '?' || text[open + 1] == '!' || text[open + 1] == '/' -> { i = tagEnd(text, open + 1) + 1; continue }
            }
            val name = tagName(text, open + 1)
            val end = tagEnd(text, open + 1)
            if (end < 0) throw IllegalArgumentException("The XMLTV file ends inside a tag")
            if (name == "tv") sawRoot = true
            if (name != "channel" && name != "programme") { i = end + 1; continue }
            val attributes = attributes(text, open + 1 + name.length, end)
            val selfClosing = text[end - 1] == '/'
            val bodyEnd = if (selfClosing) end else text.indexOf("</$name", end + 1).let { if (it < 0) text.length else it }
            val body = if (selfClosing) "" else text.substring(end + 1, bodyEnd)
            i = if (selfClosing) end + 1 else tagEnd(text, bodyEnd + 1).let { if (it < 0) text.length else it + 1 }
            if (name == "channel") {
                if (channels.size >= MAX_CHANNELS) continue
                val id = attributes["id"]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                channels += XmltvChannel(id, children(body, "display-name"))
            } else {
                val programme = programme(attributes, body) ?: continue
                if (programme.endMs > fromMs && programme.startMs < toMs) {
                    programmes.getOrPut(programme.channelId) { mutableListOf() } += programme
                }
            }
        }
        // A page that isn't a guide (a login page, an error) is a failure, not an empty guide.
        if (!sawRoot) throw IllegalArgumentException("That address isn't an XMLTV guide")
        return XmltvGuide(channels, programmes.mapValues { (_, list) -> list.sortedBy { it.startMs } })
    }

    private fun programme(attributes: Map<String, String>, body: String): XmltvProgramme? {
        val channel = attributes["channel"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val start = parseTime(attributes["start"]) ?: return null
        val stop = parseTime(attributes["stop"]) ?: return null
        if (stop <= start) return null
        // The first title is the main one; others are translations.
        val title = children(body, "title").firstOrNull() ?: return null
        return XmltvProgramme(
            channelId = channel,
            title = title,
            subTitle = children(body, "sub-title").firstOrNull(),
            startMs = start,
            endMs = stop,
            description = children(body, "desc").firstOrNull(),
            categories = children(body, "category").distinct(),
            previouslyShown = childTags(body, "previously-shown").isNotEmpty(),
            icon = childTags(body, "icon").firstNotNullOfOrNull { guideImageUrl(it["src"]) }
        )
    }

    /** The attributes of each `<tag>` in [body], for the elements that say it there rather than in text. */
    private fun childTags(body: String, tag: String): List<Map<String, String>> {
        val found = mutableListOf<Map<String, String>>()
        var i = 0
        while (true) {
            val open = body.indexOf('<', i)
            if (open < 0) break
            if (body.startsWith("<!--", open)) { i = after(body, "-->", open + 4); continue }
            if (body.startsWith("<![CDATA[", open)) { i = after(body, "]]>", open + 9); continue }
            val end = tagEnd(body, open + 1)
            if (end < 0) break
            if (tagName(body, open + 1) == tag) found += attributes(body, open + 1 + tag.length, end)
            i = end + 1
        }
        return found
    }

    /** The non-blank texts of [body]'s direct `<tag>` children, in order. */
    private fun children(body: String, tag: String): List<String> {
        val found = mutableListOf<String>()
        var i = 0
        while (true) {
            val open = body.indexOf("<$tag", i)
            if (open < 0) break
            val after = open + 1 + tag.length
            // `<title-extra>` isn't `<title>`.
            if (after < body.length && body[after] != '>' && body[after] != '/' && !body[after].isWhitespace()) { i = after; continue }
            val end = tagEnd(body, open + 1)
            if (end < 0) break
            if (body[end - 1] == '/') { i = end + 1; continue }
            val close = body.indexOf("</$tag", end + 1).let { if (it < 0) body.length else it }
            text(body.substring(end + 1, close)).takeIf { it.isNotEmpty() }?.let(found::add)
            i = close + 1
        }
        return found
    }

    /** An element's text: CDATA as it is, entities decoded, other markup dropped, trimmed. */
    internal fun text(raw: String): String = buildString {
        var i = 0
        while (i < raw.length) {
            when {
                raw.startsWith("<![CDATA[", i) -> {
                    val end = raw.indexOf("]]>", i + 9).let { if (it < 0) raw.length else it }
                    appendRange(raw, i + 9, end)
                    i = end + 3
                }
                raw[i] == '<' -> i = tagEnd(raw, i + 1).let { if (it < 0) raw.length else it + 1 }
                raw[i] == '&' -> {
                    val semi = raw.indexOf(';', i)
                    val decoded = if (semi in (i + 2)..(i + 10)) entity(raw.substring(i + 1, semi)) else null
                    if (decoded != null) { append(decoded); i = semi + 1 } else { append('&'); i++ }
                }
                else -> { append(raw[i]); i++ }
            }
        }
    }.trim()

    private fun entity(name: String): String? = when (name) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos" -> "'"
        else -> {
            val code = when {
                name.startsWith("#x") || name.startsWith("#X") -> name.substring(2).toIntOrNull(16)
                name.startsWith("#") -> name.substring(1).toIntOrNull()
                else -> null
            }
            code?.takeIf { it in 1..0x10FFFF && it !in 0xD800..0xDFFF }?.let { codePointText(it) }
        }
    }

    private fun codePointText(code: Int): String = if (code < 0x10000) {
        code.toChar().toString()
    } else {
        val v = code - 0x10000
        charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
    }

    private fun tagName(text: String, from: Int): String {
        var end = from
        while (end < text.length && !text[end].isWhitespace() && text[end] != '>' && text[end] != '/') end++
        return text.substring(from, end)
    }

    /** The index of the `>` that ends the tag whose name starts at [from]; quoted values may hold `>`. -1 when none. */
    private fun tagEnd(text: String, from: Int): Int {
        var quote: Char? = null
        var i = from
        while (i < text.length) {
            val c = text[i]
            if (quote != null) {
                if (c == quote) quote = null
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == '>') {
                return i
            }
            i++
        }
        return -1
    }

    private fun after(text: String, marker: String, from: Int): Int =
        text.indexOf(marker, from).let { if (it < 0) text.length else it + marker.length }

    /** `name="value"` pairs between [from] and [end], values decoded. */
    private fun attributes(text: String, from: Int, end: Int): Map<String, String> {
        val found = HashMap<String, String>()
        var i = from
        while (i < end) {
            while (i < end && (text[i].isWhitespace() || text[i] == '/')) i++
            val nameStart = i
            while (i < end && text[i] != '=' && !text[i].isWhitespace() && text[i] != '/') i++
            val name = text.substring(nameStart, i)
            while (i < end && text[i].isWhitespace()) i++
            if (i >= end || text[i] != '=') { i++; continue }
            i++
            while (i < end && text[i].isWhitespace()) i++
            if (i >= end) break
            val quote = text[i]
            if (quote != '"' && quote != '\'') { i++; continue }
            val close = text.indexOf(quote, i + 1).let { if (it < 0 || it > end) end else it }
            if (name.isNotEmpty()) found[name] = text(text.substring(i + 1, close))
            i = close + 1
        }
        return found
    }

    /**
     * An XMLTV time: `20261202193000 +0100`, also without seconds or without an offset (then
     * UTC, as most generators write). Null when unreadable.
     */
    fun parseTime(value: String?): Long? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val digits = text.takeWhile { it.isDigit() }
        val stamp = when (digits.length) {
            14 -> digits
            12 -> digits + "00"
            else -> return null
        }
        val year = stamp.substring(0, 4).toInt()
        val month = stamp.substring(4, 6).toInt()
        val day = stamp.substring(6, 8).toInt()
        val hour = stamp.substring(8, 10).toInt()
        val minute = stamp.substring(10, 12).toInt()
        val second = stamp.substring(12, 14).toInt()
        if (month !in 1..12 || day !in 1..daysInMonth(year, month) || hour > 23 || minute > 59 || second > 59) return null
        val offsetSeconds = offset(text.substring(digits.length).trim()) ?: return null
        val seconds = daysFromCivil(year, month, day) * 86_400L + hour * 3_600L + minute * 60L + second - offsetSeconds
        return seconds * 1_000L
    }

    /** `+0100`, `-05:30` or nothing (UTC), in seconds east of UTC. Null when unreadable. */
    private fun offset(text: String): Long? {
        if (text.isEmpty()) return 0L
        val sign = when (text[0]) {
            '+' -> 1L
            '-' -> -1L
            else -> return null
        }
        val rest = text.substring(1).replace(":", "")
        if (rest.length != 4 || !rest.all { it.isDigit() }) return null
        val hours = rest.substring(0, 2).toInt()
        val minutes = rest.substring(2, 4).toInt()
        if (hours > 18 || minutes > 59) return null
        return sign * (hours * 3_600L + minutes * 60L)
    }

    private fun daysInMonth(year: Int, month: Int): Int = when (month) {
        2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    /** Days since 1970-01-01 of a proleptic Gregorian date (Howard Hinnant's algorithm). */
    private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = (if (month <= 2) year - 1 else year).toLong()
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val mp = (month + 9) % 12
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }
}
