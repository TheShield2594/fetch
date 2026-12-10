package com.fetch.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fetch.desktop.deeplink.LinkRegistration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

/** Where the one-click install is. */
sealed interface InstallStep {
    /** [fraction] is null while the size isn't known. */
    data class Downloading(val fraction: Float?) : InstallStep
    data object Verifying : InstallStep
    /** Waiting on the system's password prompt and the package manager. */
    data object Installing : InstallStep
    /** [command], when there is one, installs it by hand (the downloaded file's path in it). */
    data class Failed(val message: String, val command: String? = null) : InstallStep
}

/**
 * The running build and the one on disk. A package manager (or the one-click install) replaces
 * the install's files while Fetch runs; the jar this build was loaded from is then gone, and the
 * new one beside it carries the new version. The banner then asks for a restart.
 */
object InstalledBuild {
    /** The jar the app's classes came from; null when running from Gradle's class folders. */
    val runningJar: File? by lazy {
        runCatching { File(AppInfo::class.java.protectionDomain.codeSource.location.toURI()) }
            .getOrNull()?.takeIf { it.isFile && it.name.endsWith(".jar") }
    }

    /** The install's root (the folder holding bin/ and lib/), for an installed or unpacked build. */
    val root: File? by lazy {
        System.getProperty("java.home")?.let { File(it).parentFile?.parentFile }
            ?.takeIf { File(it, "bin").isDirectory && File(it, "lib/app").isDirectory }
    }

    /** A version other than [running] now on disk, once [jar] is gone; null while nothing changed. */
    fun replacedBy(running: String, jar: File? = runningJar): String? {
        if (jar == null || jar.exists()) return null
        val dir = jar.parentFile ?: return null
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".jar") && f.name.startsWith(jar.name.substringBefore('-')) }
            .orEmpty()
            .firstNotNullOfOrNull(::versionIn)
            ?.takeIf { it != running }
    }

    /** The version in a jar's fetch-desktop.properties, if it has one. */
    fun versionIn(jar: File): String? = runCatching {
        ZipFile(jar).use { zip ->
            val entry = zip.getEntry("fetch-desktop.properties") ?: return null
            val props = java.util.Properties()
            zip.getInputStream(entry).use(props::load)
            props.getProperty("version")?.takeIf { it.isNotBlank() && !it.startsWith("$") }
        }
    }.getOrNull()
}

/**
 * The one-click install: downloads the release's package, checks its SHA-256 and installs it
 * through `pkexec` (the system's password prompt) with the package manager this install came
 * from; a tarball install is unpacked beside itself and swapped in. An install that follows a
 * package repository just runs its upgrade. Then [UpdateChecker.installedVersion] asks for a
 * restart, and [restart] reopens Fetch.
 */
class UpdateInstaller(
    private val scope: CoroutineScope,
    private val updates: UpdateChecker,
    private val http: OkHttpClient = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build(),
    private val cacheDir: File = cacheDir(),
    private val run: (List<String>) -> CommandResult = ::runCommand,
    private val exists: (String) -> Boolean = UpdateChecker::commandExists,
    private val root: () -> File? = { InstalledBuild.root }
) {
    data class CommandResult(val exit: Int, val output: String)

    var step: InstallStep? by mutableStateOf(null)
        private set
    private var job: Job? = null

    /** Whether the shown update installs from inside Fetch, by version; looked up by [prepare]. */
    var oneClick: Pair<String, Boolean>? by mutableStateOf(null)
        private set

    /** Looks up (off the UI thread: it may ask pacman) whether [update] installs in one click. */
    fun prepare(update: AvailableUpdate) {
        if (oneClick?.first == update.version) return
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { canInstall(update) }.getOrDefault(false) }
            oneClick = update.version to ok
        }
    }

    fun installsInOneClick(update: AvailableUpdate): Boolean = oneClick?.let { it.first == update.version && it.second } == true

    /** Whether [update] can be installed from inside Fetch; else the banner shows how to by hand. */
    fun canInstall(update: AvailableUpdate): Boolean {
        if (update.repo != null) return exists("pkexec")
        if (update.packageUrl == null || (update.packageSha256 == null && update.sumsUrl == null)) return false
        return when (update.kind) {
            ".tar.gz" -> tarballTarget() != null
            ".deb" -> exists("pkexec") && (exists("apt-get") || exists("dpkg"))
            ".rpm" -> exists("pkexec") && (exists("dnf") || exists("zypper") || exists("rpm"))
            ".pkg.tar.zst" -> exists("pkexec") && exists("pacman") && pacmanOwnerIsFetch()
            else -> false
        }
    }

    val busy: Boolean get() = step.let { it != null && it !is InstallStep.Failed }

    fun install(update: AvailableUpdate) {
        if (busy) return
        updates.acknowledge()
        // Set now, so the banner (and a second click) sees the install before it gets going.
        step = if (update.repo != null) InstallStep.Installing else InstallStep.Downloading(null)
        job = scope.launch {
            step = try {
                val installed = withContext(Dispatchers.IO) {
                    perform(update)
                    // What's on disk now; a package manager that had nothing newer changed nothing.
                    if (InstalledBuild.runningJar == null) update.version else InstalledBuild.replacedBy(AppInfo.version)
                }
                if (installed == null) {
                    InstallStep.Failed("The package manager finished, but Fetch ${update.version} isn't installed yet. The repository may not have it yet: try again in a while.")
                } else {
                    updates.markInstalled(installed)
                    null
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                null
            } catch (e: InstallFailure) {
                InstallStep.Failed(e.message.orEmpty(), e.command)
            } catch (e: Exception) {
                InstallStep.Failed("The update couldn't be installed: ${UpdateChecker.friendlyError(e)}", UpdateChecker.manualInstallCommand(update))
            }
        }
    }

    fun cancel() {
        job?.cancel()
        step = null
    }

    fun clearFailure() {
        if (step is InstallStep.Failed) step = null
    }

    private class InstallFailure(message: String, val command: String? = null) : Exception(message)

    private suspend fun perform(update: AvailableUpdate) {
        update.repo?.let { repo ->
            step = InstallStep.Installing
            asRoot(repo.rootCommand, repo.upgradeCommand)
            return
        }
        val url = update.packageUrl ?: throw InstallFailure("This release has no package for this install.")
        val name = update.packageName ?: url.substringAfterLast('/')
        val file = File(cacheDir, name)
        download(url, file)
        step = InstallStep.Verifying
        val expected = update.packageSha256 ?: update.sumsUrl?.let { sumFor(it, name) }
            ?: throw InstallFailure("This release doesn't list a checksum for $name, so Fetch won't install it unchecked.")
        val actual = sha256(file)
        if (!actual.equals(expected, ignoreCase = true)) {
            file.delete()
            throw InstallFailure("The download didn't match the release's checksum, so it wasn't installed. Try again later.")
        }
        step = InstallStep.Installing
        val manual = UpdateChecker.manualInstallCommand(update, cacheDir.path, hasDnf = exists("dnf"))
        when (update.kind) {
            ".deb" -> asRoot(if (exists("apt-get")) listOf("apt-get", "install", "-y", file.path) else listOf("dpkg", "-i", file.path), manual)
            ".rpm" -> asRoot(
                when {
                    exists("dnf") -> listOf("dnf", "install", "-y", file.path)
                    exists("zypper") -> listOf("zypper", "--non-interactive", "install", "--allow-unsigned-rpm", file.path)
                    else -> listOf("rpm", "-U", "--replacepkgs", file.path)
                },
                manual
            )
            ".pkg.tar.zst" -> asRoot(listOf("pacman", "-U", "--noconfirm", file.path), manual)
            ".tar.gz" -> swapTarball(file)
            else -> throw InstallFailure("Fetch can't install a ${update.kind} package itself.")
        }
        file.delete()
    }

    private suspend fun download(url: String, target: File) {
        target.parentFile.mkdirs()
        step = InstallStep.Downloading(null)
        val part = File(target.path + ".part")
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw InstallFailure("The download failed (GitHub answered ${response.code}).")
            val body = response.body ?: throw InstallFailure("The download came back empty.")
            val total = body.contentLength().takeIf { it > 0 }
            body.byteStream().use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var lastShown = -1
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        val percent = total?.let { (done * 100 / it).toInt() } ?: -1
                        if (percent != lastShown) {
                            lastShown = percent
                            step = InstallStep.Downloading(total?.let { done.toFloat() / it })
                        }
                    }
                }
            }
        }
        if (!part.renameTo(target)) throw InstallFailure("The download couldn't be saved in ${target.parent}.")
    }

    private fun sumFor(url: String, name: String): String? =
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) return null
            parseSums(response.body?.string().orEmpty())[name]
        }

    /** Runs [command] as root through pkexec; a refusal or failure carries [manual] for doing it by hand. */
    private fun asRoot(command: List<String>, manual: String?) {
        val result = run(listOf("pkexec") + command)
        when (result.exit) {
            0 -> return
            // pkexec: 126 is a dismissed or refused password prompt, 127 no authorization (no agent).
            126 -> throw InstallFailure("The update wasn't installed: the password prompt was closed.", manual)
            127 -> throw InstallFailure("Fetch couldn't ask for your password (no polkit agent is running). Install it from a terminal:", manual)
            else -> throw InstallFailure(
                "The package manager couldn't install the update" + (result.output.lines().lastOrNull { it.isNotBlank() }?.let { ": ${it.trim()}" } ?: "."),
                manual
            )
        }
    }

    /** The tarball install's root, when its folder's parent is writable for the swap. */
    private fun tarballTarget(): File? = root()?.takeIf { it.parentFile?.canWrite() == true && it.canWrite() }

    /**
     * Unpacks the tarball next to the install, then swaps the folders: the old one is kept as
     * `<root>.old` until the next start ([cleanUp]), as the running build still has files open in it.
     */
    private fun swapTarball(archive: File) {
        val target = tarballTarget() ?: throw InstallFailure("Fetch can't write to its own folder, so unpack the new version by hand.")
        val parent = target.parentFile
        val staging = File(parent, ".${target.name}.update")
        staging.deleteRecursively()
        staging.mkdirs()
        val untar = run(listOf("tar", "-xzf", archive.path, "-C", staging.path))
        if (untar.exit != 0) {
            staging.deleteRecursively()
            throw InstallFailure("The download couldn't be unpacked: ${untar.output.trim()}")
        }
        // The tarball holds one folder, fetch/.
        val unpacked = staging.listFiles()?.singleOrNull { it.isDirectory && File(it, "bin").isDirectory }
            ?: run { staging.deleteRecursively(); throw InstallFailure("The download isn't a Fetch build.") }
        val old = File(parent, "${target.name}.old")
        old.deleteRecursively()
        if (!target.renameTo(old)) {
            staging.deleteRecursively()
            throw InstallFailure("Fetch couldn't move its folder aside to update it.")
        }
        if (!unpacked.renameTo(target)) {
            old.renameTo(target)
            staging.deleteRecursively()
            throw InstallFailure("Fetch couldn't put the new version in place.")
        }
        staging.deleteRecursively()
    }

    /** Whether pacman's owner of this install is the `fetch` package (not an AUR build of it). */
    private fun pacmanOwnerIsFetch(): Boolean =
        run(listOf("pacman", "-Qqo", UpdateChecker.ownedPath())).let { it.exit == 0 && it.output.trim() == "fetch" }

    /**
     * Reopens Fetch once this process has exited: a small shell waits for it, then starts the
     * launcher (a launch while this one still runs would just hand over to it). False when there's
     * no launcher to start (running from Gradle).
     */
    fun restart(): Boolean {
        val launcher = LinkRegistration.launcher ?: return false
        val close = AppShutdown.requestClose ?: return false
        val pid = ProcessHandle.current().pid().toString()
        val started = runCatching {
            ProcessBuilder("sh", "-c", "while kill -0 \"$1\" 2>/dev/null; do sleep 0.2; done; exec \"$2\"", "fetch-restart", pid, launcher)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
        }.isSuccess
        if (started) close()
        return started
    }

    companion object {
        fun cacheDir(): File {
            val xdg = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }
            val base = xdg?.let(::File) ?: File(System.getProperty("user.home"), ".cache")
            return File(base, "fetch/updates")
        }

        /** `sha256sum` output (`<hex>  <name>`, or `<hex> *<name>`) as name → hex. */
        fun parseSums(text: String): Map<String, String> = text.lines().mapNotNull { line ->
            val m = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$").matchEntire(line.trim()) ?: return@mapNotNull null
            m.groupValues[2].trim() to m.groupValues[1].lowercase()
        }.toMap()

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** At start-up: the folder a tarball update replaced, and downloads left behind. */
        fun cleanUp(root: File? = InstalledBuild.root, cache: File = cacheDir()) {
            root?.let { File(it.parentFile, "${it.name}.old").takeIf(File::exists)?.deleteRecursively() }
            cache.listFiles()?.forEach { it.deleteRecursively() }
        }

        /** Runs [command], waiting up to ten minutes (a password prompt left open, a slow mirror). */
        fun runCommand(command: List<String>): CommandResult = runCatching {
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val output = StringBuilder()
            val reader = Thread { runCatching { process.inputStream.bufferedReader().forEachLine { output.appendLine(it) } } }
            reader.isDaemon = true
            reader.start()
            if (!process.waitFor(10, TimeUnit.MINUTES)) {
                process.destroyForcibly()
                return@runCatching CommandResult(-1, "timed out")
            }
            reader.join(1_000)
            CommandResult(process.exitValue(), output.toString())
        }.getOrElse { CommandResult(127, it.message.orEmpty()) }
    }
}
