package com.fetch.tv.core.streams

// cinterop puts a C struct it only sees declared (fetch_re2 is opaque) in cnames.structs.
import cnames.structs.fetch_re2
import com.fetch.tv.core.streams.re2.fetch_re2_delete
import com.fetch.tv.core.streams.re2.fetch_re2_new
import com.fetch.tv.core.streams.re2.fetch_re2_partial_match
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.Cleaner
import kotlin.native.ref.createCleaner

/**
 * Google's C++ RE2 through `fetch_re2.h` (cinterop), as UTF-8: the same linear-time engine and
 * syntax as RE2/J on the JVM. See [RegexGuard]. The compiled pattern is freed with this object.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
actual class SafeRegex internal constructor(
    private val handle: CPointer<fetch_re2>,
    private val source: String
) {
    @Suppress("unused") // Frees the C++ object once this one is collected.
    private val cleaner: Cleaner = createCleaner(handle) { fetch_re2_delete(it) }

    actual fun containsMatchIn(input: CharSequence): Boolean {
        val bytes = input.toString().encodeToByteArray()
        if (bytes.isEmpty()) return fetch_re2_partial_match(handle, null, 0.convert()) == 1
        return bytes.usePinned { pinned ->
            fetch_re2_partial_match(handle, pinned.addressOf(0), bytes.size.convert()) == 1
        }
    }

    override fun toString(): String = source
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun compileSafeRegex(pattern: String, ignoreCase: Boolean): SafeRegex? {
    val bytes = pattern.encodeToByteArray()
    if (bytes.isEmpty()) return null
    val handle = bytes.usePinned { pinned ->
        fetch_re2_new(pinned.addressOf(0), bytes.size.convert(), if (ignoreCase) 1 else 0)
    } ?: return null
    return SafeRegex(handle, pattern)
}
