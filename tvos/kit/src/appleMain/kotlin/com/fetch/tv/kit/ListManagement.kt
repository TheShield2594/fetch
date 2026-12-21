package com.fetch.tv.kit

import com.fetch.tv.data.mdblist.MdbListList
import com.fetch.tv.data.mdblist.MdbListListKind
import com.fetch.tv.data.tracking.RemoteList
import com.fetch.tv.data.website.WebsiteList

/**
 * One of the profile's own lists on Trakt, MDBList or the Fetch website, as Library › Manage lists shows it: [id] is
 * the same as its [LibraryListSummary.id], and [privacy] one of [ListPrivacy].
 */
class ManagedList(
    val id: String,
    val name: String,
    /** Trakt's description ("" for none); named apart from Objective-C's `description`. */
    val listDescription: String,
    val privacy: String
)

/**
 * The lists the open profile can change on [source] (a [LibrarySources] value: Trakt, MDBList or
 * the Fetch website),
 * as the Android TV's Library › Manage lists: the privacy each can have, whether a list has a
 * description (Trakt's), and whether they can be put in order (Trakt's). MDBList's are its own
 * static lists; dynamic, mirrored and liked ones are filled on MDBList.
 */
class ListManagement(
    val source: String,
    /** The service's name ("Trakt"), for the dialog's text. */
    val service: String,
    val privacyOptions: List<String>,
    val supportsDescription: Boolean,
    val supportsReordering: Boolean,
    val lists: List<ManagedList>
)

/** Who can see a list, as Trakt names it; MDBList's lists are private or public. */
object ListPrivacy {
    const val PRIVATE = "private"
    const val LINK = "link"
    const val FRIENDS = "friends"
    const val PUBLIC = "public"

    internal val TRAKT = listOf(PRIVATE, LINK, FRIENDS, PUBLIC)
    internal val MDBLIST = listOf(PRIVATE, PUBLIC)

    /** The website's lists belong to the profile and are never shared. */
    internal val WEBSITE = listOf(PRIVATE)

    /** Its name, in the Android TV app's English. */
    fun name(privacy: String): String = when (privacy) {
        PRIVATE -> "Private"
        LINK -> "Anyone with the link"
        FRIENDS -> "Friends"
        PUBLIC -> "Public"
        else -> privacy
    }

    /** Trakt's value, or private for one it doesn't name. */
    internal fun of(value: String?): String = TRAKT.firstOrNull { it.equals(value, ignoreCase = true) } ?: PRIVATE
}

internal fun TraktShelf.management() = ListManagement(
    LibrarySources.TRAKT, "Trakt", ListPrivacy.TRAKT, supportsDescription = true, supportsReordering = true,
    lists = lists.map { (list, _) -> ManagedList(list.id.toString(), list.name, list.description.orEmpty(), ListPrivacy.of(list.privacy)) }
)

internal fun TraktShelf.list(id: String): RemoteList? = lists.firstOrNull { it.first.id.toString() == id }?.first

internal fun TraktShelf.withList(list: RemoteList) = TraktShelf(watchlist, lists.filterNot { it.first.id == list.id } + (list to emptyList()))

internal fun TraktShelf.withChanged(list: RemoteList) = TraktShelf(watchlist, lists.map { (old, items) -> if (old.id == list.id) list to items else old to items })

internal fun TraktShelf.without(id: Long) = TraktShelf(watchlist, lists.filterNot { it.first.id == id })

/** The lists in [order] (Trakt's ids); any it doesn't name keep their place after them. */
internal fun TraktShelf.ordered(order: List<Long>) =
    TraktShelf(watchlist, lists.sortedBy { (list, _) -> order.indexOf(list.id).takeIf { it >= 0 } ?: Int.MAX_VALUE })

/** [ids] with [id] one place earlier ([up]) or later; unchanged at either end, or when it isn't there. */
internal fun <T> List<T>.moved(id: T, up: Boolean): List<T> {
    val from = indexOf(id)
    val to = if (up) from - 1 else from + 1
    if (from < 0 || to !in indices) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

/**
 * The profile's lists on the Fetch website, as the Android TV manages them: every one but its
 * watchlist (the website refuses to delete its collection, and says so), in the website's order.
 */
internal fun websiteManagement(lists: List<WebsiteList>) = ListManagement(
    LibrarySources.FETCH, "the Fetch website", ListPrivacy.WEBSITE, supportsDescription = true, supportsReordering = false,
    lists = lists.filter { it.kind != WebsiteShelf.WATCHLIST }
        .map { ManagedList(it.id, it.name, it.description.orEmpty(), ListPrivacy.PRIVATE) }
)

/** The profile's lists on this Apple TV ([com.fetch.tv.data.lists.LocalLists]): private, with a description, in an order of their own. */
internal fun localManagement(lists: List<com.fetch.tv.data.lists.LocalList>) = ListManagement(
    LibrarySources.LOCAL, ImportPlaces.DEVICE_NAME, ListPrivacy.WEBSITE, supportsDescription = true, supportsReordering = true,
    lists = lists.map { ManagedList(it.id, it.name, it.description.orEmpty(), ListPrivacy.PRIVATE) }
)

internal fun MdbListShelf.management() = ListManagement(
    LibrarySources.MDBLIST, "MDBList", ListPrivacy.MDBLIST, supportsDescription = false, supportsReordering = false,
    lists = lists.filter { it.first.kind == MdbListListKind.STATIC }
        .map { (list, _) -> ManagedList(list.key, list.name, "", if (list.private) ListPrivacy.PRIVATE else ListPrivacy.PUBLIC) }
)

/** The profile's own static list [key] ("mdblist:list:7"), or null. */
internal fun MdbListShelf.ownList(key: String): MdbListList? = lists.firstOrNull { it.first.key == key && it.first.kind == MdbListListKind.STATIC }?.first

internal fun MdbListShelf.withList(list: MdbListList) = MdbListShelf(watchlist, lists.filterNot { it.first.key == list.key } + (list to emptyList()))

internal fun MdbListShelf.withChanged(list: MdbListList) = MdbListShelf(watchlist, lists.map { (old, items) -> if (old.key == list.key) list to items else old to items })

internal fun MdbListShelf.without(key: String) = MdbListShelf(watchlist, lists.filterNot { it.first.key == key })
