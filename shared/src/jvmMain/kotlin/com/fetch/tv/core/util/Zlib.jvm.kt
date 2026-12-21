package com.fetch.tv.core.util

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

actual fun zlibInflate(bytes: ByteArray, maxBytes: Int): ByteArray? = runCatching {
    val output = ByteArrayOutputStream()
    InflaterInputStream(bytes.inputStream(), Inflater()).use { input ->
        val buffer = ByteArray(4096)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            if (output.size() > maxBytes) return null
        }
    }
    output.toByteArray()
}.getOrNull()
