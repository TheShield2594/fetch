package com.fetch.tv.data.youtube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The anonymous visitor id player requests carry. Without one YouTube has issued, or with one it
 * has stopped trusting, it answers most videos "Sign in to confirm you're not a bot"; the same
 * request with a new id plays. So a bot check is first a reason to ask for a new id, and only
 * a reason to pause once new ids are refused too.
 *
 * Asked of InnerTube directly rather than read from the watch page: that page redirects TV
 * browsers to the mobile site, and answers 429 from networks where the player API still works.
 */
object YouTubeVisitorId {
    const val URL = "${YouTubeInnerTube.INNERTUBE_URL}/visitor_id?prettyPrint=false"

    /** How many new ids a play may ask for. YouTube refuses some new ids too, so one isn't enough. */
    const val MAX_REFRESHES = 2

    val headers: Map<String, String> = mapOf(
        "content-type" to "application/json",
        "user-agent" to YouTubeInnerTube.WEB_USER_AGENT,
        "x-youtube-client-name" to YouTubeInnerTube.WEB_CLIENT_NAME_ID,
        "x-youtube-client-version" to YouTubeInnerTube.WEB_CLIENT_VERSION,
    )

    val body: String = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", YouTubeInnerTube.WEB_CLIENT_NAME)
                put("clientVersion", YouTubeInnerTube.WEB_CLIENT_VERSION)
            }
        }
    }.toString()

    /** The id in the endpoint's answer; null when there is none, or it isn't JSON. */
    fun parse(response: String): String? {
        val root = runCatching { Json.parseToJsonElement(response) }.getOrNull() as? JsonObject
        val id = (root?.get("responseContext") as? JsonObject)?.get("visitorData") as? JsonPrimitive
        return id?.contentOrNull?.takeIf { it.isNotBlank() }
    }
}
