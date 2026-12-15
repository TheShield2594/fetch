package com.fetch.tv.core.util

/** [bytes] in standard Base64 with padding (`java.util.Base64.getEncoder()`). */
expect fun base64Encode(bytes: ByteArray): String

/**
 * [text] decoded from URL-safe Base64, padding optional (`java.util.Base64.getUrlDecoder()`).
 * Throws IllegalArgumentException for anything else.
 */
expect fun base64UrlDecode(text: String): ByteArray

/** `java.net.URLEncoder.encode(text, "UTF-8")`: form encoding, a space as `+`. */
expect fun formUrlEncode(text: String): String

/**
 * `java.net.URLDecoder.decode(text, "UTF-8")`: `+` as a space and `%XX` escapes as UTF-8.
 * Throws IllegalArgumentException for a malformed escape.
 */
expect fun formUrlDecode(text: String): String

/** `String.format(Locale.US, "%.<decimals>f", value)`: half-up, `.` as the decimal point. */
expect fun formatFixed(value: Double, decimals: Int): String

/** [text] in Unicode Normalization Form D (canonical decomposition). */
expect fun normalizeNfd(text: String): String
