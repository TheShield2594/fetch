package com.fetch.tv.kit

import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.website.device.DeviceFiles
import com.fetch.tv.data.website.device.DeviceSecrets
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.serialization.json.Json
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringByDeletingLastPathComponent
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/**
 * Where the app keeps secrets: the sign-in to the Fetch website and profile tokens. The Swift
 * app implements it with the Keychain.
 */
interface SecretStore {
    fun read(key: String): String?

    /** Stores [value] under [key]; null deletes it. */
    fun write(key: String, value: String?)
}

internal class SecretStoreAdapter(private val store: SecretStore) : DeviceSecrets {
    override fun read(key: String) = store.read(key)
    override fun write(key: String, value: String?) = store.write(key, value)
}

/** Files under [root] (the app's Application Support folder). */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class FolderFiles(private val root: String) : DeviceFiles {
    private fun full(path: String) = "${root.trimEnd('/')}/$path"

    override fun read(path: String): String? = NSString.stringWithContentsOfFile(full(path), NSUTF8StringEncoding, null)

    override fun write(path: String, text: String?) {
        val target = full(path)
        val manager = NSFileManager.defaultManager
        if (text == null) {
            manager.removeItemAtPath(target, error = null)
            return
        }
        @Suppress("CAST_NEVER_SUCCEEDS")
        val folder = (target as NSString).stringByDeletingLastPathComponent
        manager.createDirectoryAtPath(folder, withIntermediateDirectories = true, attributes = null, error = null)
        @Suppress("CAST_NEVER_SUCCEEDS")
        val content = NSString.create(string = text)
        content.writeToFile(target, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    }
}

/** Kept in memory only: for previews and tests. */
internal class MemoryFiles : DeviceFiles {
    val values = HashMap<String, String>()
    override fun read(path: String) = values[path]
    override fun write(path: String, text: String?) {
        if (text == null) values.remove(path) else values[path] = text
    }
}

internal open class MemorySecrets : DeviceSecrets {
    val values = HashMap<String, String>()
    override fun read(key: String) = values[key]
    override fun write(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
}

/**
 * A profile's watch progress file (progress.json, the desktop's format). A missing or
 * unreadable file reads as empty, as on the desktop.
 */
internal class ProgressStore(private val files: DeviceFiles, private val path: String) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): ProgressFile {
        val text = files.read(path) ?: return ProgressFile()
        return try {
            json.decodeFromString(ProgressFile.serializer(), text)
        } catch (_: Exception) {
            ProgressFile()
        }
    }

    fun save(file: ProgressFile) = files.write(path, json.encodeToString(ProgressFile.serializer(), file))
}
