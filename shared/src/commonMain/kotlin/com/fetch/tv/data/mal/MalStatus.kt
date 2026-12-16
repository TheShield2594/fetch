package com.fetch.tv.data.mal

import com.fetch.tv.core.util.formUrlDecode
import com.fetch.tv.data.anime.AnimeListStatus

/** MyAnimeList's list status as the shared [AnimeListStatus]; a rewatch is [AnimeListStatus.REPEATING]. */
fun malStatusOf(value: String?, rewatching: Boolean): AnimeListStatus? {
    if (rewatching) return AnimeListStatus.REPEATING
    return when (value) {
        "watching" -> AnimeListStatus.CURRENT
        "completed" -> AnimeListStatus.COMPLETED
        "on_hold" -> AnimeListStatus.PAUSED
        "dropped" -> AnimeListStatus.DROPPED
        "plan_to_watch" -> AnimeListStatus.PLANNING
        else -> null
    }
}

/** [status] as MyAnimeList names it. */
fun malStatusName(status: AnimeListStatus): String = when (status) {
    AnimeListStatus.CURRENT, AnimeListStatus.REPEATING -> "watching"
    AnimeListStatus.COMPLETED -> "completed"
    AnimeListStatus.PAUSED -> "on_hold"
    AnimeListStatus.DROPPED -> "dropped"
    AnimeListStatus.PLANNING -> "plan_to_watch"
}

data class MalCallback(val code: String, val state: String?)

/**
 * What was pasted after MyAnimeList's sign-in: the code on its own, or the callback page's whole
 * address (`…/mal-callback.html?code=…&state=…`), whose state is then checked too.
 */
fun parseMalCallback(value: String): MalCallback? {
    val text = value.trim()
    if (text.isEmpty()) return null
    if (!text.contains("code=")) {
        return text.takeIf { it.none(Char::isWhitespace) && it.length <= 2048 }?.let { MalCallback(it, null) }
    }
    val query = text.substringAfter('?', text).substringBefore('#')
    val params = query.split('&').mapNotNull { part ->
        val key = part.substringBefore('=', "")
        if (key.isEmpty()) null else key to formUrlDecode(part.substringAfter('='))
    }.toMap()
    val code = params["code"]?.takeIf(String::isNotBlank) ?: return null
    return MalCallback(code, params["state"])
}
