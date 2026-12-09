package com.fetch.desktop.player

import com.fetch.tv.domain.model.Stream
import java.io.File

/**
 * Plays a stream in mpv in its own window: an mpv on the PATH, or mpv's Flatpak (io.mpv.Mpv).
 * Without mpv, a YouTube page opens in the browser. Any other link fails with how to install mpv
 * ([Result.Failed.missingMpv]) rather than going to xdg-open, which for an https link is usually
 * a browser downloading the file. The built-in player (libmpv drawing into Fetch's window) is
 * [com.fetch.desktop.player.embedded.EmbeddedMpv]; this one is for YouTube videos and trailers
 * played in a separate window.
 *
 * With mpv, Fetch also opens mpv's JSON IPC socket ([ipcSocket]) and reads the position from it,
 * which is how Continue Watching knows where you stopped. `start` resumes from there.
 */
object ExternalPlayer {

    sealed interface Result {
        /**
         * [player] is the program's name, for the confirmation message. [process] and
         * [ipcSocket] are set when it is mpv, so the caller can follow the playback position.
         */
        data class Started(
            val player: String,
            val process: Process? = null,
            val ipcSocket: File? = null,
            /** mpv's output (and yt-dlp's, through it), owner-readable, for [failureReason]. */
            val outputLog: File? = null
        ) : Result
        /**
         * [link] is set when mpv is missing ([missingMpv]): the stream's link, for "Copy link", so
         * it can be opened in another player.
         */
        data class Failed(val message: String, val link: String? = null) : Result {
            val missingMpv: Boolean get() = link != null
        }
    }

    /**
     * How to start mpv: [launcher] is the command before mpv's own options. [location] says where
     * it is, for Settings ("/usr/bin/mpv", or "Flatpak (io.mpv.Mpv)").
     */
    class Mpv internal constructor(
        val location: String,
        private val flatpak: String? = null
    ) {
        val isFlatpak: Boolean get() = flatpak != null

        /**
         * The command before mpv's options. A Flatpak mpv runs in a sandbox with its own /tmp and
         * runtime directory, so [shared] (where the IPC socket and the private launch files are)
         * is opened to it.
         */
        fun launcher(shared: File? = null): List<String> {
            val flatpak = flatpak ?: return listOf(location)
            return buildList {
                add(flatpak)
                add("run")
                shared?.let { add("--filesystem=${flatpakFilesystem(it)}") }
                add(FLATPAK_ID)
            }
        }

        companion object {
            /** An mpv executable at [path]. */
            fun at(path: String) = Mpv(path)

            /** mpv's Flatpak, run with the `flatpak` at [flatpakPath]. */
            fun flatpak(flatpakPath: String = "flatpak") = Mpv("Flatpak ($FLATPAK_ID)", flatpakPath)
        }
    }

    const val FLATPAK_ID = "io.mpv.Mpv"

    /** [dir] as Flatpak's --filesystem names it: `xdg-run/…` inside the runtime directory, else its path. */
    internal fun flatpakFilesystem(dir: File, runtimeDir: String? = System.getenv("XDG_RUNTIME_DIR")): String {
        val runtime = runtimeDir?.takeIf { it.isNotBlank() }?.let { File(it).absoluteFile.toPath().normalize() }
        val path = dir.absoluteFile.toPath().normalize()
        return if (runtime != null && path.startsWith(runtime) && path != runtime) {
            "xdg-run/" + runtime.relativize(path).toString()
        } else {
            path.toString()
        }
    }

    /** The command line that plays [stream], or null when Fetch can't play it. */
    fun command(
        stream: Stream,
        title: String,
        mpv: Mpv? = findMpv(),
        ipcSocket: File? = null,
        options: List<String> = emptyList(),
        /** mpv's --start as given ("754" or "42%"). */
        start: String? = null,
        /** Where the link and headers go instead of the command line ([PrivateLaunch.create]); null puts them there. */
        privateLaunch: PrivateLaunch? = null
    ): List<String>? {
        val target = playableTarget(stream) ?: return null
        if (mpv == null) return if (isYouTubePage(target)) listOf("xdg-open", target) else null
        // A Flatpak mpv is given the directory of the socket and the private files.
        // Only Fetch's own folder: never a directory it shares with other programs' sockets.
        val shared = (ipcSocket?.parentFile ?: privateLaunch?.playlist?.parentFile)
            ?.takeIf { mpv.isFlatpak && it.name == OWN_DIR_NAME }
        return buildList {
            addAll(mpv.launcher(shared))
            add("--force-window=immediate")
            add("--force-media-title=$title")
            if (start != null) add("--start=$start")
            if (ipcSocket != null) add("--input-ipc-server=${ipcSocket.absolutePath}")
            addAll(options)
            if (privateLaunch != null) {
                // Read from this user's own files: nothing secret in /proc/<pid>/cmdline.
                privateLaunch.config?.let { add("--include=${it.absolutePath}") }
                add("--playlist=${privateLaunch.playlist.absolutePath}")
                return@buildList
            }
            stream.behaviorHints?.proxyHeaders?.request.orEmpty().forEach { (name, value) ->
                // One header per option: a comma inside a value would split a combined list.
                add("--http-header-fields-append=$name: $value")
            }
            add("--")
            add(target)
        }
    }

    /**
     * The link and its headers for mpv's window, kept off its command line: any local user can
     * read a process's arguments (`/proc/<pid>/cmdline`, `ps`), and a debrid link or an addon's
     * header is a credential. The headers go in a config file mpv [--include]s, the link in a
     * one-entry playlist, both created readable by this user only and deleted when mpv exits.
     */
    class PrivateLaunch internal constructor(val config: File?, val playlist: File) {
        fun delete() {
            config?.delete()
            playlist.delete()
        }

        companion object {
            /**
             * The files for [stream], or null to keep the old command line: a link or header with
             * a line break (it couldn't be written safely), or files that can't be made private.
             */
            fun create(stream: Stream, dir: File = privateDir()): PrivateLaunch? {
                val target = playableTarget(stream) ?: return null
                val headers = stream.behaviorHints?.proxyHeaders?.request.orEmpty()
                if (!lineSafe(target) || headers.any { (k, v) -> !lineSafe(k) || !lineSafe(v) }) return null
                if (!posix) return null
                var config: File? = null
                return try {
                    config = headers.takeIf { it.isNotEmpty() }?.let { privateFile(dir, ".conf", configText(it)) }
                    PrivateLaunch(config, privateFile(dir, ".m3u", playlistText(target)))
                } catch (_: Exception) {
                    config?.delete()
                    null
                }
            }

            /** mpv config lines for [headers]: one option per header, each value length-prefixed (`%n%`) so nothing in it is parsed. */
            internal fun configText(headers: Map<String, String>): String = headers.entries.joinToString("") { (name, value) ->
                val header = "$name: $value"
                "http-header-fields-append=%${header.toByteArray(Charsets.UTF_8).size}%$header\n"
            }

            internal fun playlistText(target: String): String = "#EXTM3U\n$target\n"

            internal fun lineSafe(text: String): Boolean = text.none { it == '\n' || it == '\r' || it == '\u0000' }

            private val posix: Boolean by lazy { "posix" in java.nio.file.FileSystems.getDefault().supportedFileAttributeViews() }

            private fun privateFile(dir: File, suffix: String, text: String): File {
                val attrs = java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
                val path = java.nio.file.Files.createTempFile(dir.toPath(), "fetch-mpv-", suffix, attrs)
                try {
                    java.nio.file.Files.writeString(path, text)
                } catch (e: Exception) {
                    java.nio.file.Files.deleteIfExists(path)
                    throw e
                }
                return path.toFile().apply { deleteOnExit() }
            }
        }
    }

    /** The name of Fetch's own folder for mpv's socket and launch files ([ownDir]). */
    internal const val OWN_DIR_NAME = "fetch-mpv"

    /**
     * Fetch's own folder (mode 700) for mpv's socket and launch files: in the user's runtime
     * directory, else in their cache directory. Null when neither can be made. A Flatpak mpv is
     * let into this folder only ([Mpv.launcher]), never a directory it shares with anything else.
     */
    private fun ownDir(): File? {
        val runtime = System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() }?.let(::File)
            ?.takeIf { it.isDirectory && it.canWrite() }
        val cache = (System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() } ?: (System.getProperty("user.home") + "/.cache"))
            .let(::File)
        return listOfNotNull(runtime, cache).firstNotNullOfOrNull { parent -> ownFolderIn(parent) }
    }

    private fun ownFolderIn(parent: File): File? {
        val own = File(parent, OWN_DIR_NAME)
        return runCatching {
            if (!own.isDirectory) {
                val attrs = java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))
                java.nio.file.Files.createDirectories(own.toPath(), attrs)
            }
            own.takeIf { it.isDirectory && it.canWrite() }
        }.getOrNull()
    }

    /** [ownDir], else the temp directory (for an mpv on the PATH, which isn't sandboxed). */
    private fun privateDir(): File = ownDir() ?: File(System.getProperty("java.io.tmpdir"))

    /**
     * [options] are extra mpv options from the player settings ([MpvArgs]). With [captureOutput],
     * mpv's output goes to [Result.Started.outputLog], which the caller hands to [failureReason]
     * (that deletes it); otherwise it's discarded.
     */
    fun play(
        stream: Stream,
        title: String,
        start: String? = null,
        options: List<String> = emptyList(),
        captureOutput: Boolean = false
    ): Result {
        val mpv = findMpv()
        if (mpv == null) {
            playableTarget(stream)?.takeUnless(::isYouTubePage)?.let { return missingMpv(it) }
        }
        // A Flatpak mpv can only reach Fetch's own folder: without one, it starts without the
        // socket and the private files (no position follow-up, the link on its command line).
        val dir = when {
            mpv == null -> null
            mpv.isFlatpak -> ownDir()
            else -> privateDir()
        }
        val socket = dir?.let(::newIpcSocket)
        val privateLaunch = dir?.let { PrivateLaunch.create(stream, it) }
        val command = command(stream, title, mpv, ipcSocket = socket, options = options, start = start, privateLaunch = privateLaunch)
        if (command == null) {
            privateLaunch?.delete()
            return Result.Failed("This source has no playable link. Fetch plays direct and debrid links only.")
        }
        val result = start(command, socket, captureOutput, isMpv = mpv != null)
        if (privateLaunch != null) {
            // mpv reads them as it starts; they go when it exits (or now, if it didn't start).
            val process = (result as? Result.Started)?.process
            if (process == null) privateLaunch.delete() else process.onExit().thenRun { privateLaunch.delete() }
        }
        return result
    }

    /** Plays a plain link, such as a YouTube trailer (mpv resolves it through yt-dlp). */
    fun playUrl(url: String, title: String, mpv: Mpv? = findMpv()): Result {
        val command = when {
            mpv != null -> mpv.launcher() + listOf("--force-window=immediate", "--force-media-title=$title", "--", url)
            isYouTubePage(url) -> listOf("xdg-open", url)
            else -> return missingMpv(url)
        }
        return start(command, ipcSocket = null, isMpv = mpv != null)
    }

    /** Why a stream can't play without mpv, and how to install it here. */
    fun missingMpvMessage(): String =
        "mpv isn't installed, so Fetch can't play this. Install it (${MpvInstall.command()}), or copy the link to play it elsewhere."

    private fun missingMpv(link: String) = Result.Failed(missingMpvMessage(), link = link)

    /** A YouTube watch page: without mpv, the browser plays it. */
    internal fun isYouTubePage(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host }.getOrNull()?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return false
        return host == "youtube.com" || host == "youtu.be" || host == "music.youtube.com"
    }

    private fun start(command: List<String>, ipcSocket: File?, captureOutput: Boolean = false, isMpv: Boolean): Result {
        return try {
            // mpv's output is kept (in a file only its owner can read) so a link mpv or yt-dlp
            // couldn't open can say why, instead of the window just closing.
            val log = if (isMpv && captureOutput) runCatching { java.nio.file.Files.createTempFile("fetch-mpv-", ".log").toFile() }.getOrNull() else null
            val process = ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(log?.let { ProcessBuilder.Redirect.to(it) } ?: ProcessBuilder.Redirect.DISCARD)
                .start()
            log?.deleteOnExit()
            Result.Started(
                player = if (isMpv) "mpv" else "your browser",
                process = process.takeIf { isMpv },
                ipcSocket = ipcSocket.takeIf { isMpv },
                outputLog = log
            )
        } catch (e: Exception) {
            Result.Failed(if (isMpv) "Couldn't start mpv: ${e.message}" else "Couldn't open your browser: ${e.message}")
        }
    }

    /**
     * Why mpv couldn't play, from its output: the last error it or yt-dlp printed ("ERROR: Sign
     * in to confirm your age", "could not find cookies database"). Null when it printed none.
     * The log is deleted after reading.
     */
    fun failureReason(log: File?): String? {
        if (log == null) return null
        return try {
            // Only the tail is kept while reading: the log grows with the whole playback.
            val tail = ArrayDeque<String>(FAILURE_TAIL_LINES)
            log.useLines { lines ->
                lines.forEach { line ->
                    if (tail.size == FAILURE_TAIL_LINES) tail.removeFirst()
                    tail.addLast(line)
                }
            }
            tail.lastOrNull { line ->
                line.contains("ERROR", ignoreCase = false) || line.contains("Failed to recognize file format") ||
                    line.contains("could not find", ignoreCase = true)
            }?.let(::cleanErrorLine)
        } catch (_: Exception) {
            null
        } finally {
            log.delete()
        }
    }

    private const val FAILURE_TAIL_LINES = 200

    /** "[ytdl_hook] ERROR: [youtube] abc: Sign in…" → "Sign in…". */
    internal fun cleanErrorLine(line: String): String =
        line.replace(Regex("""^\s*(\[[^\]]+]\s*)+"""), "")
            .replace(Regex("""^ERROR:\s*"""), "")
            .replace(Regex("""^\[[^\]]+]\s*[\w-]+:\s*"""), "")
            .trim()
            .take(200)

    /** A fresh socket path in the user's runtime directory (or the temp directory). */
    private fun newIpcSocket(dir: File): File =
        File(dir, "fetch-mpv-${ProcessHandle.current().pid()}-${System.nanoTime()}.sock")

    /** The link mpv opens for [stream], or null when Fetch can't play it. */
    fun playableUrl(stream: Stream): String? = playableTarget(stream)

    /** Whether Fetch can play [stream]: a direct link, or a YouTube id mpv resolves through yt-dlp. */
    fun canPlay(stream: Stream): Boolean = playableTarget(stream) != null

    private fun playableTarget(stream: Stream): String? {
        if (stream.isTorrent() || stream.needsClientDebridResolve()) return null
        stream.getStreamUrl()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let { return it }
        stream.ytId?.takeIf { it.isNotBlank() }?.let { return "https://www.youtube.com/watch?v=$it" }
        return null
    }

    /** mpv on the PATH, else mpv's Flatpak (installed for this user or system-wide), else null. */
    fun findMpv(): Mpv? {
        onPath("mpv")?.let { return Mpv.at(it) }
        val flatpak = onPath("flatpak") ?: return null
        return Mpv.flatpak(flatpak).takeIf { flatpakInstalled() }
    }

    private fun onPath(name: String): String? = System.getenv("PATH").orEmpty()
        .split(File.pathSeparatorChar)
        .filter { it.isNotBlank() }
        .map { File(it, name) }
        .firstOrNull { it.isFile && it.canExecute() }
        ?.absolutePath

    /** Whether io.mpv.Mpv is installed, read from Flatpak's folders rather than by running `flatpak`. */
    private fun flatpakInstalled(): Boolean {
        val userData = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
            ?: (System.getProperty("user.home") + "/.local/share")
        val installs = listOfNotNull(
            System.getenv("FLATPAK_USER_DIR")?.takeIf { it.isNotBlank() },
            "$userData/flatpak",
            System.getenv("FLATPAK_SYSTEM_DIR")?.takeIf { it.isNotBlank() },
            "/var/lib/flatpak"
        )
        return installs.any { File(it, "app/$FLATPAK_ID/current/active").exists() }
    }
}
