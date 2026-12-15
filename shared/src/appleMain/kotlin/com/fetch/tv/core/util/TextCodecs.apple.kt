package com.fetch.tv.core.util

import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCanonicalMapping

// The portable implementations are checked against the JVM's in TextCodecsParityTest.
actual fun base64Encode(bytes: ByteArray): String = portableBase64Encode(bytes)

actual fun base64UrlDecode(text: String): ByteArray = portableBase64UrlDecode(text)

actual fun formUrlEncode(text: String): String = portableFormUrlEncode(text)

actual fun formUrlDecode(text: String): String = portableFormUrlDecode(text)

actual fun formatFixed(value: Double, decimals: Int): String = portableFormatFixed(value, decimals)

// Foundation's NFD. Unicode versions can differ from the JVM's for newly assigned characters.
@Suppress("CAST_NEVER_SUCCEEDS")
actual fun normalizeNfd(text: String): String = (text as NSString).decomposedStringWithCanonicalMapping
