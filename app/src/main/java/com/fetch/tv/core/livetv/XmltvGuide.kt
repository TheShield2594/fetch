package com.fetch.tv.core.livetv

import com.fetch.tv.domain.livetv.guideImageUrl
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.InputStream
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream

/** A channel in an XMLTV file: its `id` (what playlists call `tvg-id`) and its display names. */
data class XmltvChannel(val id: String, val names: List<String>)

/** A programme in an XMLTV file, in epoch milliseconds. */
data class XmltvProgramme(
    val channelId: String,
    val title: String,
    val subTitle: String?,
    val startMs: Long,
    val endMs: Long,
    /** Its `<category>` values ("Sports", "Football"), for Live Now. */
    val categories: List<String> = emptyList(),
    /** It has `<previously-shown>`: a repeat. */
    val previouslyShown: Boolean = false,
    /** Its first usable `<icon src>` (#1676). */
    val icon: String? = null
)

/**
 * An XMLTV guide (#684), the format IPTV providers publish their EPG in. Only the programmes
 * inside the window it was read for are kept, so a week-long file doesn't stay in memory.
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
        channels.forEach { channel -> channel.names.forEach { name -> putIfAbsent(normalize(name), channel.id) } }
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

object XmltvParser {
    private val TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

    /**
     * Reads an XMLTV document, gzipped or not, keeping the programmes that overlap [fromMs] to
     * [toMs]. Unreadable programmes (no channel, title or times) are skipped, not fatal.
     */
    fun parse(input: InputStream, fromMs: Long, toMs: Long): XmltvGuide {
        val stream = ungzipped(input)
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(stream, null)
        val channels = mutableListOf<XmltvChannel>()
        val programmes = HashMap<String, MutableList<XmltvProgramme>>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "channel" -> readChannel(parser)?.let(channels::add)
                "programme" -> readProgramme(parser)?.let { programme ->
                    if (programme.endMs > fromMs && programme.startMs < toMs) {
                        programmes.getOrPut(programme.channelId) { mutableListOf() } += programme
                    }
                }
            }
        }
        return XmltvGuide(channels, programmes.mapValues { (_, list) -> list.sortedBy { it.startMs } })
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
        val local = runCatching { LocalDateTime.parse(stamp, TIME) }.getOrNull() ?: return null
        val offsetText = text.substring(digits.length).trim()
        val offset = if (offsetText.isEmpty()) {
            ZoneOffset.UTC
        } else {
            runCatching { ZoneOffset.of(offsetText.replace(Regex("^([+-]\\d{2})(\\d{2})$"), "$1:$2")) }.getOrNull()
                ?: return null
        }
        return local.toInstant(offset).toEpochMilli()
    }

    private fun ungzipped(input: InputStream): InputStream {
        val buffered = BufferedInputStream(input)
        buffered.mark(2)
        val first = buffered.read()
        val second = buffered.read()
        buffered.reset()
        // The gzip magic number: providers serve `guide.xml.gz` with any content type.
        return if (first == 0x1f && second == 0x8b) GZIPInputStream(buffered) else buffered
    }

    private fun readChannel(parser: XmlPullParser): XmltvChannel? {
        val id = parser.getAttributeValue(null, "id")?.trim()
        val names = mutableListOf<String>()
        readChildren(parser, "channel") { tag ->
            if (tag == "display-name") parser.nextText().trim().takeIf { it.isNotEmpty() }?.let(names::add) else skip(parser)
        }
        return id?.takeIf { it.isNotEmpty() }?.let { XmltvChannel(it, names) }
    }

    private fun readProgramme(parser: XmlPullParser): XmltvProgramme? {
        val channel = parser.getAttributeValue(null, "channel")?.trim()
        val start = parseTime(parser.getAttributeValue(null, "start"))
        val stop = parseTime(parser.getAttributeValue(null, "stop"))
        var title: String? = null
        var subTitle: String? = null
        val categories = mutableListOf<String>()
        var previouslyShown = false
        var icon: String? = null
        readChildren(parser, "programme") { tag ->
            when (tag) {
                // The first title is the main one; others are translations.
                "title" -> parser.nextText().trim().let { if (title == null && it.isNotEmpty()) title = it }
                "sub-title" -> parser.nextText().trim().let { if (subTitle == null && it.isNotEmpty()) subTitle = it }
                "category" -> parser.nextText().trim().let { if (it.isNotEmpty() && it !in categories) categories += it }
                "previously-shown" -> {
                    previouslyShown = true
                    skip(parser)
                }
                "icon" -> {
                    if (icon == null) icon = guideImageUrl(parser.getAttributeValue(null, "src"))
                    skip(parser)
                }
                else -> skip(parser)
            }
        }
        if (channel.isNullOrEmpty() || title == null || start == null || stop == null || stop <= start) return null
        return XmltvProgramme(channel, title!!, subTitle, start, stop, categories, previouslyShown, icon)
    }

    /** Calls [onChild] at each child element's start tag until [tag] ends; [onChild] consumes the element. */
    private inline fun readChildren(parser: XmlPullParser, tag: String, onChild: (String) -> Unit) {
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) return
            if (event == XmlPullParser.END_TAG && parser.name == tag) return
            if (event == XmlPullParser.START_TAG) onChild(parser.name)
        }
    }

    private fun skip(parser: XmlPullParser) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }
}
