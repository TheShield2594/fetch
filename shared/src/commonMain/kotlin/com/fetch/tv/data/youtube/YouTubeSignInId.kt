package com.fetch.tv.data.youtube

/** A sign-in and the channel it acts as; two reads with the same identity are the same account. */
data class YouTubeSignInId(val location: Any?, val refreshToken: String?, val pageId: String?)
