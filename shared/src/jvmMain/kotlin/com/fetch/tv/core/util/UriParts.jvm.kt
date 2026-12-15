package com.fetch.tv.core.util

import java.net.URI

actual fun parseUri(text: String): UriParts? {
    val uri = runCatching { URI(text) }.getOrNull() ?: return null
    return UriParts(uri.scheme, uri.host, uri.rawPath, uri.rawQuery)
}
