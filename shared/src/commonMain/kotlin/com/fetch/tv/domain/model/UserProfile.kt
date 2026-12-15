package com.fetch.tv.domain.model

data class UserProfile(
    val id: Int,
    val name: String,
    val avatarColorHex: String,
    val usesPrimaryAddons: Boolean = false,
    val avatarId: String? = null,
    val avatarUrl: String? = null,
    val profileBackgroundId: String? = null,
    val profileBackgroundUrl: String? = null,
    /**
     * A Simple profile: big text and cards, Continue Watching and one row of favourites on Home,
     * no sources, codecs or addon names, next episode always on, and Back from the player goes
     * Home. A preset next to Kids, for anyone who wants Fetch to be like a channel. Kept on this
     * TV; a paired website doesn't carry it yet.
     */
    val isSimple: Boolean = false
) {
    val isPrimary: Boolean get() = id == 1
}
