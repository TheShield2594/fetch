package com.fetch.tv.data.mediaserver.emby

import com.fetch.tv.data.mediaserver.ServerPlaybackSession
import com.fetch.tv.data.mediaserver.ServerSeekThumbnails
import com.fetch.tv.data.mediaserver.ServerSession
import com.fetch.tv.data.mediaserver.ServerTitleQuery
import com.fetch.tv.data.mediaserver.mediabrowser.Endpoint
import com.fetch.tv.data.mediaserver.mediabrowser.MediaBrowserProvider
import com.fetch.tv.data.mediaserver.mediabrowser.PublicInfo
import com.fetch.tv.data.mediaserver.mediabrowser.ServerClientIdentity
import com.fetch.tv.data.mediaserver.mediabrowser.pathSegment
import okhttp3.OkHttpClient

internal class EmbyProvider(
    http: OkHttpClient,
    identity: ServerClientIdentity
) : MediaBrowserProvider(authorizationHeader = "X-Emby-Authorization", apiPath = "/emby", http = http, identity = identity) {
    override val id: String = "emby"
    override val displayName: String = "Emby"
    override val minimumVersion: String = "4.7"

    /**
     * Emby serves its scrub thumbnails as a BIF index once "thumbnail image extraction" has run
     * for the library (#659). Whether it has is only known by asking: a 404 means none.
     */
    override suspend fun seekThumbnails(session: ServerSession, playback: ServerPlaybackSession): ServerSeekThumbnails? {
        val mediaSource = java.net.URLEncoder.encode(playback.mediaSourceId, Charsets.UTF_8.name())
        return ServerSeekThumbnails.Bif(
            url = apiUrl(session, "/Videos/${pathSegment(playback.target.item.itemId)}/index.bif?Width=320&MediaSourceId=$mediaSource"),
            headers = authorizationHeaders(session)
        )
    }

    override fun isSupported(info: PublicInfo): Boolean =
        info.productName?.contains("Jellyfin", ignoreCase = true) != true && isSupportedVersion(info.version)

    override fun viewsEndpoint(userId: String) = Endpoint("/Users/${pathSegment(userId)}/Views")

    override fun itemsEndpoint(userId: String) = Endpoint("/Users/${pathSegment(userId)}/Items")

    override fun itemEndpoint(userId: String, itemId: String) =
        Endpoint("/Users/${pathSegment(userId)}/Items/${pathSegment(itemId)}")

    override fun resumeEndpoint(userId: String) = Endpoint("/Users/${pathSegment(userId)}/Items/Resume")

    override fun playedEndpoint(userId: String, itemId: String) =
        Endpoint("/Users/${pathSegment(userId)}/PlayedItems/${pathSegment(itemId)}")

    override fun titleLookupQuery(query: ServerTitleQuery): Map<String, String>? {
        val ids = listOfNotNull(
            query.ids.imdb?.let { "imdb.$it" },
            query.ids.tmdb?.let { "tmdb.$it" },
            query.ids.tvdb?.let { "tvdb.$it" }
        )
        return if (ids.isEmpty()) null else mapOf("anyProviderIdEquals" to ids.joinToString(","))
    }
}
