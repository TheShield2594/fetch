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
    /** Its `<category>` values ("Sports", "Football"), each once, for Live Now. */
    val categories: List<String> = emptyList(),
    /** It has `<previously-shown>`: a repeat. */
    val previouslyShown: Boolean = false,
    /** Its first usable `<icon src>` (#1676). */
    val icon: String? = null,
    /** Where it can be watched again, when its `catchup-id` is an address (#1695). */
    val catchUpUrl: String? = null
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
        image = icon,
        catchUpUrl = catchUpUrl
    )
}

/**
 * An XMLTV guide, the format IPTV providers publish their EPG in, as a TV app reads one for an
 * addon (#684). Only the programmes inside the window it was read for are kept, so a week-long file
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
 * Reads an XMLTV document piece by piece, so a guide of hundreds of megabytes is never in memory
 * whole: [feed] it as it arrives, then [finish]. Only what the guide keeps, and the element being
 * read, are held.
 *
 * A plain scan (no regular expressions, no XML library), so it runs the same on every platform.
 * It reads the `channel` and `programme` elements and the few children the guide shows; anything
 * else is passed over. A malformed element is skipped, not fatal. Not safe for use from more than
 * one thread at a time.
 *
 * Keeps the programmes that overlap [fromMs] to [toMs]. [keepDescriptions] off leaves out what
 * each is about, which is most of a guide's text, for an app that doesn't show it. Programmes over
 * by [fromMs] are kept back to [catchUpFromMs] when they can be watched again.
 */
class XmltvReader(
    private val fromMs: Long,
    private val toMs: Long,
    private val keepDescriptions: Boolean = true,
    private val catchUpFromMs: Long = fromMs
) {
    private val channels = mutableListOf<XmltvChannel>()
    private val programmes = HashMap<String, MutableList<XmltvProgramme>>()
    /** One copy of each text that repeats all through a file: channel ids and categories. */
    private val repeated = HashMap<String, String>()
    private var sawRoot = false
    private var unclosed = 0

    /** What has arrived and isn't read yet: the start of an element, mostly. */
    private var pending = ""
    /** Set inside a comment or CDATA section: everything up to this is passed over. */
    private var skipUntil: String? = null
    /** The first bytes of a character split between two pieces. */
    private var splitBytes = ByteArray(0)

    /** The next piece of the document. Throws [IllegalArgumentException] when it can't be XMLTV. */
    fun feed(text: String) {
        if (text.isEmpty()) return
        val all = if (pending.isEmpty()) text else pending + text
        val readTo = read(all, last = false)
        pending = all.substring(readTo)
    }

    /** The next [length] bytes of a UTF-8 document; a character may be split between pieces. */
    fun feed(bytes: ByteArray, length: Int = bytes.size) {
        val all = if (splitBytes.isEmpty()) bytes else splitBytes + bytes.copyOf(length)
        val size = if (splitBytes.isEmpty()) length else all.size
        val whole = size - unfinishedCharacterBytes(all, size)
        splitBytes = all.copyOfRange(whole, size)
        feed(all.decodeToString(0, whole))
    }

    /**
     * The guide, once the whole document was fed. Throws [IllegalArgumentException] when it wasn't
     * an XMLTV document, or ended inside a tag.
     */
    fun finish(): XmltvGuide {
        read(pending, last = true)
        pending = ""
        // A page that isn't a guide (a login page, an error) is a failure, not an empty guide.
        require(sawRoot) { "That address isn't an XMLTV guide" }
        return XmltvGuide(channels, programmes.mapValues { (_, list) -> list.sortedBy { it.startMs } })
    }

    /**
     * Reads every whole element of [text] and returns where the unread rest starts. With [last],
     * nothing follows [text].
     */
    private fun read(text: String, last: Boolean): Int {
        var i = 0
        while (true) {
            skipUntil?.let { marker ->
                val found = text.indexOf(marker, i)
                // The marker itself may be split between pieces.
                if (found < 0) return maxOf(i, text.length - (marker.length - 1))
                i = found + marker.length
                skipUntil = null
            }
            val open = text.indexOf('<', i)
            if (open < 0) return text.length
            // Too short to tell a comment from a tag yet.
            if (!last && text.length - open < CDATA.length) return open
            if (open + 1 >= text.length) return text.length
            if (text.startsWith(COMMENT, open)) { i = open + COMMENT.length; skipUntil = "-->"; continue }
            if (text.startsWith(CDATA, open)) { i = open + CDATA.length; skipUntil = "]]>"; continue }
            val end = XmltvText.tagEnd(text, open + 1)
            val declaration = text[open + 1] == '?' || text[open + 1] == '!' || text[open + 1] == '/'
            if (end < 0) {
                if (last && declaration) return text.length
                require(!last && text.length - open <= MAX_ELEMENT_CHARS) { "The XMLTV file ends inside a tag" }
                return open
            }
            if (declaration) { i = end + 1; continue }
            val name = XmltvText.tagName(text, open + 1)
            if (name == "tv") sawRoot = true
            if (name != "channel" && name != "programme") { i = end + 1; continue }

            if (text[end - 1] == '/') {
                element(name, text, open, end, "")
                i = end + 1
                continue
            }
            val close = XmltvText.closingTag(text, name, end + 1)
            val closeEnd = if (close < 0) -1 else XmltvText.tagEnd(text, close + 1)
            if (closeEnd < 0) {
                // An element that never closes is passed over, so it can't hold the rest of the file.
                if (!last && text.length - open <= MAX_ELEMENT_CHARS) return open
                // Looking that far for each one of a file full of them would never end.
                require(last || ++unclosed <= MAX_UNCLOSED) { "The XMLTV file's elements don't close" }
                i = end + 1
                continue
            }
            // A programme outside the window is most of a long guide: its children aren't read.
            element(name, text, open, end, null, close)
            i = closeEnd + 1
        }
    }

    /** The element whose start tag runs from [open] to [end]; its children are [body], or run up to [close]. */
    private fun element(name: String, text: String, open: Int, end: Int, body: String?, close: Int = end) {
        val attributes = XmltvText.attributes(text, open + 1 + name.length, end)
        if (name == "channel") {
            if (channels.size >= XmltvParser.MAX_CHANNELS) return
            val id = attributes["id"]?.trim()?.takeIf { it.isNotEmpty() } ?: return
            channels += XmltvChannel(shared(id), XmltvText.children(body ?: text.substring(end + 1, close), "display-name"))
            return
        }
        val channel = attributes["channel"]?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val start = XmltvParser.parseTime(attributes["start"]) ?: return
        val stop = XmltvParser.parseTime(attributes["stop"]) ?: return
        if (stop <= start || start >= toMs) return
        // Providers give either the whole address or a number only a playlist can turn into one.
        val catchUpUrl = httpAddress(attributes["catchup-id"])
        if (stop <= if (catchUpUrl != null) minOf(fromMs, catchUpFromMs) else fromMs) return
        val children = body ?: text.substring(end + 1, close)
        // The first title is the main one; others are translations.
        val title = XmltvText.children(children, "title").firstOrNull() ?: return
        val id = shared(channel)
        programmes.getOrPut(id) { mutableListOf() } += XmltvProgramme(
            channelId = id,
            title = title,
            subTitle = XmltvText.children(children, "sub-title").firstOrNull(),
            startMs = start,
            endMs = stop,
            description = if (keepDescriptions) XmltvText.children(children, "desc").firstOrNull() else null,
            categories = XmltvText.children(children, "category").distinct().map(::shared),
            previouslyShown = XmltvText.childTags(children, "previously-shown").isNotEmpty(),
            icon = XmltvText.childTags(children, "icon").firstNotNullOfOrNull { guideImageUrl(it["src"]) },
            catchUpUrl = catchUpUrl
        )
    }

    private fun shared(text: String): String = repeated.getOrPut(text) { text }

    /** How many of the last bytes of [bytes] (up to [size]) start a UTF-8 character that isn't all there. */
    private fun unfinishedCharacterBytes(bytes: ByteArray, size: Int): Int {
        for (back in 1..minOf(3, size)) {
            val byte = bytes[size - back].toInt() and 0xff
            if (byte and 0xC0 == 0x80) continue
            val length = when {
                byte >= 0xF0 -> 4
                byte >= 0xE0 -> 3
                byte >= 0xC0 -> 2
                else -> 1
            }
            return if (length > back) back else 0
        }
        return 0
    }

    private companion object {
        const val COMMENT = "<!--"
        const val CDATA = "<![CDATA["

        /** The longest element waited for: real ones are a few thousand characters. */
        const val MAX_ELEMENT_CHARS = 1_000_000
        const val MAX_UNCLOSED = 20
    }
}

/** Reading XMLTV whole, and its times. [XmltvReader] reads one as it arrives. */
object XmltvParser {
    /** The most channels read from one file; a provider's whole world list isn't one addon's. */
    const val MAX_CHANNELS = 50_000

    /**
     * The programmes in [text] that overlap [fromMs] to [toMs], with its channels. Throws
     * [IllegalArgumentException] when [text] isn't an XMLTV document.
     */
    fun parse(text: String, fromMs: Long, toMs: Long): XmltvGuide =
        XmltvReader(fromMs, toMs).apply { feed(text) }.finish()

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

    /** `+0100`, `-05:30`, `+01`, `Z` or nothing (UTC), in seconds east of UTC. Null when unreadable. */
    private fun offset(text: String): Long? {
        if (text.isEmpty() || text == "Z") return 0L
        val sign = when (text[0]) {
            '+' -> 1L
            '-' -> -1L
            else -> return null
        }
        val rest = text.substring(1).replace(":", "").let { if (it.length == 2) it + "00" else it }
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

/** The bits of XML a guide needs. */
internal object XmltvText {
    /** The non-blank texts of [body]'s direct `<tag>` children, in order. */
    fun children(body: String, tag: String): List<String> {
        val found = mutableListOf<String>()
        var i = 0
        while (true) {
            val open = body.indexOf('<', i)
            if (open < 0) break
            val markup = afterCommentOrCdata(body, open)
            if (markup >= 0) { i = markup; continue }
            // `<title-extra>` isn't `<title>`.
            if (!body.startsWith(tag, open + 1) || tagName(body, open + 1) != tag) { i = open + 1; continue }
            val end = tagEnd(body, open + 1)
            if (end < 0) break
            if (body[end - 1] == '/') { i = end + 1; continue }
            val close = closingTag(body, tag, end + 1).let { if (it < 0) body.length else it }
            text(body.substring(end + 1, close)).takeIf { it.isNotEmpty() }?.let(found::add)
            i = close + 1
        }
        return found
    }

    /** An element's text: CDATA as it is, entities decoded, other markup dropped, trimmed. */
    fun text(raw: String): String = buildString {
        var i = 0
        while (i < raw.length) {
            when {
                raw.startsWith("<![CDATA[", i) -> {
                    val end = raw.indexOf("]]>", i + 9).let { if (it < 0) raw.length else it }
                    appendRange(raw, i + 9, end)
                    i = end + 3
                }
                raw.startsWith("<!--", i) -> i = after(raw, "-->", i + 4)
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

    fun tagName(text: String, from: Int): String {
        var end = from
        while (end < text.length && !text[end].isWhitespace() && text[end] != '>' && text[end] != '/') end++
        return text.substring(from, end)
    }

    /** The index of the `>` that ends the tag whose name starts at [from]; quoted values may hold `>`. -1 when none. */
    fun tagEnd(text: String, from: Int): Int {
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

    /** The attributes of each `<tag>` in [body], for the elements that say it there rather than in text. */
    fun childTags(body: String, tag: String): List<Map<String, String>> {
        // Most programmes have none, and a guide has very many programmes.
        if (!body.contains("<$tag")) return emptyList()
        val found = mutableListOf<Map<String, String>>()
        var i = 0
        while (true) {
            val open = body.indexOf('<', i)
            if (open < 0) break
            val markup = afterCommentOrCdata(body, open)
            if (markup >= 0) { i = markup; continue }
            val end = tagEnd(body, open + 1)
            if (end < 0) break
            if (tagName(body, open + 1) == tag) found += attributes(body, open + 1 + tag.length, end)
            i = end + 1
        }
        return found
    }

    /** Where `</name` starts, from [from], outside comments and CDATA (a description may quote one). -1 when none. */
    fun closingTag(text: String, name: String, from: Int): Int {
        var i = from
        while (true) {
            val open = text.indexOf('<', i)
            if (open < 0) return -1
            if (text.startsWith("/", open + 1) && text.startsWith(name, open + 2)) return open
            val markup = afterCommentOrCdata(text, open)
            i = if (markup >= 0) markup else open + 1
        }
    }

    /** Where the comment or CDATA section starting at [open] ends (the end of [text] when it doesn't); -1 when it is neither. */
    private fun afterCommentOrCdata(text: String, open: Int): Int = when {
        text.startsWith("<!--", open) -> after(text, "-->", open + 4)
        text.startsWith("<![CDATA[", open) -> after(text, "]]>", open + 9)
        else -> -1
    }

    /** Where the text after [marker] starts, looking from [from]; the end when it never comes. */
    private fun after(text: String, marker: String, from: Int): Int =
        text.indexOf(marker, from).let { if (it < 0) text.length else it + marker.length }

    /** `name="value"` pairs between [from] and [end], values decoded. */
    fun attributes(text: String, from: Int, end: Int): Map<String, String> {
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
}
