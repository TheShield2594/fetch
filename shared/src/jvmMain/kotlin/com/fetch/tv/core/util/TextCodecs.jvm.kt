package com.fetch.tv.core.util

import java.net.URLDecoder
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Base64
import java.util.Locale

actual fun base64Encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

actual fun base64UrlDecode(text: String): ByteArray = Base64.getUrlDecoder().decode(text)

actual fun formUrlEncode(text: String): String = URLEncoder.encode(text, "UTF-8")

actual fun formUrlDecode(text: String): String = URLDecoder.decode(text, "UTF-8")

actual fun formatFixed(value: Double, decimals: Int): String = String.format(Locale.US, "%.${decimals}f", value)

actual fun normalizeNfd(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
