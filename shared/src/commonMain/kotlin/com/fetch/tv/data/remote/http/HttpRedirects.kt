package com.fetch.tv.data.remote.http

/**
 * Which redirects a transport follows by itself: only those within the request's origin
 * (scheme, host and port), or from http:// up to https:// on the same host. The website's
 * requests carry the pairing secret and profile tokens in their own headers, which a redirect to
 * another origin would otherwise take along; such a redirect comes back as the answer it is.
 */
object HttpRedirects {
    const val MAX = 5
    private val CODES = setOf(301, 302, 303, 307, 308)
    private val ORIGIN = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://([^/?#]*)")

    /**
     * The request to send next when [response] redirects [request] within its origin (or up to
     * HTTPS on its host), else null. A 303, and a 301 or 302 answering anything but GET or HEAD, becomes a bodiless GET.
     */
    fun next(request: HttpRequest, response: HttpResponse): HttpRequest? {
        if (response.code !in CODES) return null
        val location = response.header("Location")?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val target = resolve(request.url, location) ?: return null
        val from = origin(request.url) ?: return null
        val to = origin(target) ?: return null
        val upgrade = from.first == "http" && to.first == "https" && from.second == to.second
        if (to != from && !upgrade) return null
        val toGet = response.code == 303 || (response.code in setOf(301, 302) && request.method !in setOf("GET", "HEAD"))
        return if (toGet) HttpRequest("GET", target, request.headers)
        else HttpRequest(request.method, target, request.headers, request.body, request.contentType)
    }

    /**
     * Where a file asked for at [url] is instead, when the answer [code] with [location] sends it
     * on; else null. To another host too, as a file host's addresses often do: a file is asked
     * for without headers, so there is nothing to take along. Never from https:// down to http://.
     */
    fun nextFile(url: String, code: Int, location: String?): String? {
        if (code !in CODES) return null
        val target = resolve(url, location?.trim()?.takeIf(String::isNotEmpty) ?: return null) ?: return null
        val from = origin(url)?.first ?: return null
        val to = origin(target)?.first ?: return null
        return target.takeIf { to == "https" || (to == "http" && from == "http") }
    }

    private fun resolve(base: String, location: String): String? {
        if (ORIGIN.containsMatchIn(location)) return location
        val match = ORIGIN.find(base) ?: return null
        val scheme = match.groupValues[1]
        return when {
            location.startsWith("//") -> "$scheme:$location"
            location.startsWith("/") -> match.value + location
            else -> {
                val path = base.substring(match.value.length).substringBefore('?').substringBefore('#')
                match.value + path.substringBeforeLast('/', "") + "/" + location
            }
        }
    }

    /** Scheme, host and port, with the scheme's default port filled in; null for an address it can't read. */
    private fun origin(url: String): Triple<String, String, Int>? {
        val match = ORIGIN.find(url) ?: return null
        val scheme = match.groupValues[1].lowercase()
        val authority = match.groupValues[2].substringAfterLast('@')
        val (host, port) = if (authority.startsWith("[")) {
            authority.substringBefore(']') + "]" to authority.substringAfter(']').removePrefix(":")
        } else {
            authority.substringBefore(':') to (if (':' in authority) authority.substringAfter(':') else "")
        }
        val number = port.toIntOrNull() ?: when (scheme) {
            "https" -> 443
            "http" -> 80
            else -> -1
        }
        return Triple(scheme, host.lowercase(), number)
    }
}
