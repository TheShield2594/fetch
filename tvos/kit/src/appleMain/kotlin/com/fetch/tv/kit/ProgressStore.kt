package com.fetch.tv.kit

import com.fetch.tv.data.history.ProgressFile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.serialization.json.Json
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/**
 * The watch progress file (progress.json, the desktop's format) in [directory]. A missing or
 * unreadable file reads as empty, as on the desktop.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class ProgressStore(private val directory: String?) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val path get() = directory?.let { "$it/progress.json" }

    fun load(): ProgressFile {
        val path = path ?: return ProgressFile()
        val text = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null) ?: return ProgressFile()
        return try {
            json.decodeFromString(ProgressFile.serializer(), text)
        } catch (_: Exception) {
            ProgressFile()
        }
    }

    fun save(file: ProgressFile) {
        val dir = directory ?: return
        NSFileManager.defaultManager.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
        @Suppress("CAST_NEVER_SUCCEEDS")
        val text = NSString.create(string = json.encodeToString(ProgressFile.serializer(), file))
        text.writeToFile(path!!, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    }
}
