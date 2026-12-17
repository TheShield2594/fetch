package com.fetch.tv.kit

import com.fetch.tv.data.website.WebsiteList
import com.fetch.tv.data.website.WebsiteListItem

/**
 * The open profile's lists on the Fetch website with their titles, as last read, for the title
 * page's Fetch watchlist and lists buttons. Smart lists (filled from rules on the website) are
 * left out: nothing can be added to them. Changes made here edit it at once, so it needn't be
 * read again; the Library reads the website itself each time.
 */
internal class WebsiteShelf(val lists: List<Pair<WebsiteList, List<WebsiteListItem>>>) {
    /** The profile's watchlist, which every website profile has. */
    val watchlist: WebsiteList? get() = lists.firstOrNull { it.first.kind == WATCHLIST }?.first

    /** Where [contentId] (the website's id for the title) is: its watchlist, and each other list. */
    fun membership(contentId: String) = ListMembership(
        watchlisted = lists.any { (list, items) -> list.kind == WATCHLIST && items.any { it.imdbId == contentId } },
        lists = lists.filter { it.first.kind != WATCHLIST }.mapIndexed { index, (list, items) ->
            ListChoice(index.toLong(), list.name, items.any { it.imdbId == contentId }, key = list.id)
        }
    )

    fun has(listId: String): Boolean = lists.any { it.first.id == listId }

    fun withListed(listId: String, item: WebsiteListItem, on: Boolean) = WebsiteShelf(lists.map { (list, items) ->
        if (list.id != listId) list to items
        else {
            val rest = items.filterNot { it.imdbId == item.imdbId }
            list to (if (on) listOf(item) + rest else rest)
        }
    })

    companion object {
        const val WATCHLIST = "watchlist"
    }
}
