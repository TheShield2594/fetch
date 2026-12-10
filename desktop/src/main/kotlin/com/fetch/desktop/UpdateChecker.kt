package com.fetch.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fetch.desktop.data.AppDirs
import com.fetch.desktop.data.JsonFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/** A package repository this install follows, so the system's package manager brings updates. */
enum class PackageRepo(
    /** What a user runs in a terminal to install the update from it. */
    val upgradeCommand: String,
    /** The same, run as root by the one-click install (through pkexec); null when it can't be. */
    val rootCommand: List<String>?
) {
    APT(
        "sudo apt update && sudo apt install --only-upgrade fetch",
        listOf("sh", "-c", "apt-get update && apt-get install -y --only-upgrade fetch")
    ),
    DNF(
        "sudo dnf upgrade --refresh fetch",
        listOf("dnf", "upgrade", "-y", "--refresh", "fetch")
    ),
    ZYPPER(
        "sudo zypper refresh && sudo zypper update fetch",
        listOf("sh", "-c", "zypper --non-interactive refresh && zypper --non-interactive update fetch")
    ),
    /** The AUR's fetch-desktop-bin: AUR helpers build as the user, so no one-click install. */
    AUR("yay -Syu fetch-desktop-bin", null)
}

/**
 * A newer release on GitHub, with the Linux package that fits this install. [repo] when this
 * install follows one of Fetch's package repositories, so the package manager installs it and
 * nothing needs downloading.
 */
data class AvailableUpdate(
    val version: String,
    val pageUrl: String,
    val packageUrl: String?,
    /** The first line of the release notes, for the banner. */
    val notes: String?,
    val repo: PackageRepo? = null,
    /** The whole release notes (Markdown), for "What's new". */
    val releaseNotes: String? = null,
    /** The package file's name, as the browser saves it. */
    val packageName: String? = null,
    /** The package's SHA-256 (hex), from GitHub's asset digest, when GitHub gave one. */
    val packageSha256: String? = null,
    /** The release's SHA256SUMS file, the checksum's other source. */
    val sumsUrl: String? = null,
    /** The package kind this install takes (see [UpdateChecker.packageKind]). */
    val kind: String = ".tar.gz"
) {
    val viaApt: Boolean get() = repo == PackageRepo.APT
}

/** What Settings › About and the banner remember across launches, in `updates.json`. */
@Serializable
data class UpdatePrefs(
    /** "Skip this version": hidden until a newer one is out. */
    val skippedVersion: String? = null,
    /** "Later": [laterVersion] stays hidden until [laterUntil] (epoch ms). */
    val laterVersion: String? = null,
    val laterUntil: Long = 0,
    /** The version the desktop was last told about, so a notification goes out once per version. */
    val notifiedVersion: String? = null
)

/**
 * The TV app's update check, for desktop: GitHub releases, stable only unless betas are wanted,
 * newer by semantic version. [UpdateInstaller] installs what it finds; failing that, the banner
 * says how to (the repository's command, or the downloaded package's).
 */
class UpdateChecker(
    private val scope: CoroutineScope,
    private val http: OkHttpClient = OkHttpClient(),
    private val current: () -> String = { AppInfo.version },
    private val releasesUrl: String = "https://api.github.com/repos/TheShield2594/fetch/releases?per_page=20",
    /** Tells the desktop (a system notification) about a newer version, once per version. */
    private val notifier: (AvailableUpdate) -> Unit = { DesktopNotification.updateAvailable(it) },
    /** Where "Later", "Skip" and the notified version are kept; null keeps them in memory (tests). */
    private val prefsFile: JsonFile<UpdatePrefs>? = JsonFile(File(AppDirs.config, "updates.json"), UpdatePrefs.serializer(), ::UpdatePrefs),
    private val clock: () -> Long = System::currentTimeMillis,
    /** This install's package kind and repository, looked up off the UI thread. */
    private val detect: () -> Pair<String, PackageRepo?> = ::detectInstall
) {
    var available: AvailableUpdate? by mutableStateOf(null)
        private set
    var checking by mutableStateOf(false)
        private set
    /** The last result, for Settings › About ("Fetch is up to date"). */
    var status: String? by mutableStateOf(null)
        private set
    /**
     * A newer Fetch already installed over this one (by the one-click install, apt or by hand)
     * while this one runs: the banner asks for a restart. See [InstalledBuild].
     */
    var installedVersion: String? by mutableStateOf(null)
        private set

    private var prefs: UpdatePrefs by mutableStateOf(runCatching { prefsFile?.load() }.getOrNull() ?: UpdatePrefs())

    /** The banner is hidden for a skipped version, and for a while after "Later". */
    val hidden: Boolean
        get() {
            val version = available?.version ?: return true
            val p = prefs
            return version == p.skippedVersion || (version == p.laterVersion && clock() < p.laterUntil)
        }

    /** "Later": hide this version's banner for a day (and its notification, as it's known). */
    fun later() {
        val version = available?.version ?: return
        save(prefs.copy(laterVersion = version, laterUntil = clock() + LATER_MS, notifiedVersion = version))
    }

    /** "Skip this version": hidden until a newer one is out. */
    fun skip() {
        val version = available?.version ?: return
        save(prefs.copy(skippedVersion = version, notifiedVersion = version))
    }

    /** "Check now" brings a skipped or postponed version back. */
    fun unhide() {
        if (prefs.skippedVersion != null || prefs.laterVersion != null) save(prefs.copy(skippedVersion = null, laterVersion = null, laterUntil = 0))
    }

    /** An install or download was started: the user knows about this version. */
    fun acknowledge() {
        val version = available?.version ?: return
        if (prefs.notifiedVersion != version) save(prefs.copy(notifiedVersion = version))
    }

    fun markInstalled(version: String?) {
        installedVersion = version
    }

    private fun save(value: UpdatePrefs) {
        prefs = value
        prefsFile?.let { file -> scope.launch(Dispatchers.IO) { runCatching { file.save(value) } } }
    }

    /**
     * Looks for a newer release. [notify] (the periodic background check) also raises a system
     * notification for a version not announced yet, for when Fetch's window isn't in front.
     */
    fun check(beta: Boolean, notify: Boolean = false) {
        if (checking) return
        // Set before launching, so a second call can't start a parallel check in between.
        checking = true
        scope.launch {
            try {
                val (releases, install) = withContext(Dispatchers.IO) { fetch() to detect() }
                val found = pick(releases, current(), beta, install.first, install.second)
                available = found
                if (found != null && notify && !hidden && found.version != prefs.notifiedVersion) {
                    save(prefs.copy(notifiedVersion = found.version))
                    withContext(Dispatchers.IO) { runCatching { notifier(found) } }
                }
                status = when {
                    found == null -> "Fetch ${current()} is up to date"
                    else -> "Fetch ${found.version} is available"
                }
            } catch (e: Exception) {
                status = "Couldn't check for updates: ${friendlyError(e)}"
            } finally {
                checking = false
            }
        }
    }

    private fun fetch(): List<Release> {
        val request = Request.Builder().url(releasesUrl).header("Accept", "application/vnd.github+json").build()
        http.newCall(request).execute().use { response ->
            if (response.code == 403 || response.code == 429) throw RateLimited()
            check(response.isSuccessful) { "GitHub answered ${response.code}" }
            return json.decodeFromString(response.body?.string().orEmpty())
        }
    }

    private class RateLimited : Exception()

    @Serializable
    data class Asset(val name: String = "", val browser_download_url: String = "", val digest: String? = null)

    @Serializable
    data class Release(
        val tag_name: String = "",
        val html_url: String = "",
        val body: String? = null,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val assets: List<Asset> = emptyList()
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** How long "Later" hides a version. */
        const val LATER_MS = 24 * 60 * 60 * 1000L

        /** The release asset listing every package's SHA-256, as `sha256sum` writes it. */
        const val SUMS_ASSET = "SHA256SUMS"

        /** Why a check failed, in words: offline, GitHub's rate limit, else the error itself. */
        fun friendlyError(e: Throwable): String = when (e) {
            is java.net.UnknownHostException, is java.net.ConnectException, is java.net.NoRouteToHostException ->
                "GitHub can't be reached. Are you online?"
            is java.net.SocketTimeoutException -> "GitHub took too long to answer. Try again in a moment."
            is RateLimited -> "GitHub is limiting requests from this network. Fetch tries again in a few hours."
            else -> e.message ?: e.javaClass.simpleName
        }

        /** This install's package kind, and the repository its package manager follows for it. */
        fun detectInstall(): Pair<String, PackageRepo?> {
            val kind = packageKind()
            val repo = when (kind) {
                ".deb" -> PackageRepo.APT.takeIf { aptRepoConfigured() }
                ".rpm" -> rpmRepo()
                ".pkg.tar.zst" -> PackageRepo.AUR.takeIf { pacmanOwner() == AUR_PACKAGE }
                else -> null
            }
            return kind to repo
        }

        /**
         * The package this install came from, by which package manager owns its files: ".pkg.tar.zst"
         * (pacman), ".deb" (dpkg), ".rpm" (rpm), else ".tar.gz" (the tarball, also when it was
         * unpacked into /opt by hand). [owns] runs a query command and says whether it succeeded.
         */
        fun packageKind(
            home: String = System.getProperty("java.home").orEmpty(),
            owns: (List<String>) -> Boolean = ::succeeds
        ): String {
            if (!home.startsWith("/opt/")) return ".tar.gz"
            val path = ownedPath(home)
            val queries = listOf(
                ".pkg.tar.zst" to listOf("pacman", "-Qqo", path),
                ".deb" to listOf("dpkg", "-S", path),
                ".rpm" to listOf("rpm", "-qf", path)
            )
            return queries.firstOrNull { (_, command) -> owns(command) }?.first ?: ".tar.gz"
        }

        /** A file of the bundled runtime (every package ships it), else the install's folder. */
        fun ownedPath(home: String = System.getProperty("java.home").orEmpty()): String =
            File(home, "release").takeIf { it.isFile }?.path
                ?: ("/opt/" + home.removePrefix("/opt/").substringBefore('/'))

        /** The AUR package's name (its PKGBUILD is desktop/packaging/aur). */
        const val AUR_PACKAGE = "fetch-desktop-bin"

        /** The pacman package that owns this install, if pacman knows it. */
        fun pacmanOwner(): String? = runCatching {
            val process = ProcessBuilder("pacman", "-Qqo", ownedPath()).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly()
                null
            } else {
                out.trim().takeIf { process.exitValue() == 0 && it.isNotEmpty() }
            }
        }.getOrNull()

        /** True when [command] runs and exits 0 within a few seconds; false if it's missing. */
        private fun succeeds(command: List<String>): Boolean = runCatching {
            val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly()
                false
            } else {
                process.exitValue() == 0
            }
        }.getOrDefault(false)

        /** Fetch's package repositories on GitHub Pages (APT at the root, RPM under /rpm). */
        const val APT_REPO_HOST = "theshield2594.github.io/fetch"

        /** What a user runs to install an update from the APT repository. */
        val APT_UPGRADE_COMMAND: String get() = PackageRepo.APT.upgradeCommand

        /**
         * Whether apt follows Fetch's repository: an entry in sources.list or sources.list.d (the
         * one-line .list form or deb822 .sources) that isn't commented out and names its URL.
         */
        fun aptRepoConfigured(sources: List<String> = aptSources()): Boolean = sources.any { text ->
            // deb822 stanzas are separated by blank lines; a one-line entry is its own stanza.
            text.split(Regex("\\n\\s*\\n")).any { stanza ->
                val lines = stanza.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                val names = lines.any { line ->
                    line.contains(APT_REPO_HOST, ignoreCase = true) &&
                        (line.startsWith("deb ") || line.startsWith("deb\t") || line.startsWith("URIs:", ignoreCase = true))
                }
                val disabled = lines.any { line ->
                    line.startsWith("Enabled:", ignoreCase = true) && line.substringAfter(':').trim().equals("no", ignoreCase = true)
                }
                names && !disabled
            }
        }

        private fun aptSources(): List<String> {
            val files = listOf(File("/etc/apt/sources.list")) +
                (File("/etc/apt/sources.list.d").listFiles { f -> f.name.endsWith(".list") || f.name.endsWith(".sources") }?.toList().orEmpty())
            return files.mapNotNull { runCatching { it.readText() }.getOrNull() }
        }

        /**
         * Whether a .repo file (dnf's or zypper's, the same INI form) has an enabled section whose
         * baseurl names Fetch's repository.
         */
        fun rpmRepoConfigured(files: List<String>): Boolean = files.any { text ->
            text.split(Regex("(?m)^\\s*\\[")).any { section ->
                val lines = section.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith(";") }
                val names = lines.any { line ->
                    (line.startsWith("baseurl", ignoreCase = true) || line.startsWith("mirrorlist", ignoreCase = true)) &&
                        line.contains(APT_REPO_HOST, ignoreCase = true)
                }
                val disabled = lines.any { line ->
                    line.replace(" ", "").equals("enabled=0", ignoreCase = true)
                }
                names && !disabled
            }
        }

        private fun rpmRepo(): PackageRepo? {
            fun repoFiles(dir: String) = File(dir).listFiles { f -> f.name.endsWith(".repo") }?.mapNotNull { runCatching { it.readText() }.getOrNull() }.orEmpty()
            return when {
                rpmRepoConfigured(repoFiles("/etc/yum.repos.d")) -> PackageRepo.DNF
                rpmRepoConfigured(repoFiles("/etc/zypp/repos.d")) -> PackageRepo.ZYPPER
                else -> null
            }
        }

        /**
         * One line for the banner from a release's notes: the first change under GitHub's
         * "What's Changed" when there is one, else the first bullet, else the first line of text;
         * without Markdown marks or the generated " by @someone in <link>".
         */
        fun summary(body: String?): String? {
            val lines = body?.lines()?.map { it.trim() } ?: return null
            val bullet = Regex("^[-*+]\\s+(.+)$")
            val changed = lines.indexOfFirst { it.trimStart('#', ' ').equals("What's Changed", ignoreCase = true) }
            val pick = (if (changed >= 0) lines.drop(changed + 1).firstNotNullOfOrNull { bullet.matchEntire(it)?.groupValues?.get(1) } else null)
                ?: lines.firstNotNullOfOrNull { bullet.matchEntire(it)?.groupValues?.get(1) }
                ?: lines.firstOrNull { it.isNotBlank() && !it.startsWith("#") }
                ?: return null
            return pick
                .replace(Regex("\\s+by @\\S+ in \\S+$"), "")
                .replace(Regex("\\[([^\\]]*)]\\([^)]*\\)"), "$1")
                .replace(Regex("[*_`]"), "")
                .trim()
                .takeIf { it.isNotEmpty() }
        }

        /** The newest release above [current] (betas only when [beta]), or null. */
        fun pick(releases: List<Release>, current: String, beta: Boolean, kind: String, repo: PackageRepo? = null): AvailableUpdate? {
            val local = Version.parse(current) ?: return null
            return releases
                .filter { !it.draft && (beta || (!it.prerelease && Version.parse(it.tag_name)?.prerelease?.isEmpty() == true)) }
                .mapNotNull { r -> Version.parse(r.tag_name)?.let { it to r } }
                .filter { it.first > local }
                .maxByOrNull { it.first }
                ?.let { (_, r) ->
                    val asset = r.assets.firstOrNull { it.name.contains("linux") && it.name.endsWith(kind) }
                    val stable = !r.prerelease && Version.parse(r.tag_name)?.prerelease?.isEmpty() == true
                    AvailableUpdate(
                        version = r.tag_name.removePrefix("v"),
                        pageUrl = r.html_url,
                        packageUrl = asset?.browser_download_url,
                        notes = summary(r.body),
                        // The repositories only carry stable releases, so a beta still downloads.
                        repo = repo?.takeIf { stable },
                        releaseNotes = r.body?.takeIf { it.isNotBlank() },
                        packageName = asset?.name,
                        packageSha256 = asset?.digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase(),
                        sumsUrl = r.assets.firstOrNull { it.name == SUMS_ASSET }?.browser_download_url,
                        kind = kind
                    )
                }
        }

        /**
         * What to run in a terminal to install [update]'s package once saved in [folder] (a
         * path, or "." for "the folder you saved it in"), by package kind. Null for the tarball.
         */
        fun manualInstallCommand(update: AvailableUpdate, folder: String = ".", hasDnf: Boolean = commandExists("dnf")): String? {
            update.repo?.let { return it.upgradeCommand }
            val name = update.packageName ?: return null
            val path = shellQuote(if (folder == ".") "./$name" else File(folder, name).path)
            return when (update.kind) {
                ".deb" -> "sudo apt install $path"
                ".rpm" -> if (hasDnf) "sudo dnf install $path" else "sudo zypper install $path"
                ".pkg.tar.zst" -> "sudo pacman -U $path"
                else -> null
            }
        }

        /** [s] as a single shell word: left bare when it's plain, else single-quoted. */
        fun shellQuote(s: String): String =
            if (s.isNotEmpty() && s.all { it.isLetterOrDigit() || it in "./_-+~:=@%," }) s else "'" + s.replace("'", "'\\''") + "'"

        /** Whether [name] is a command on PATH. */
        fun commandExists(name: String): Boolean =
            System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).any { dir -> dir.isNotEmpty() && File(dir, name).canExecute() }
    }
}

/** A semantic version, compared as the TV app's updater does (a release outranks its betas). */
data class Version(val major: Long, val minor: Long, val patch: Long, val prerelease: List<String>) : Comparable<Version> {
    override fun compareTo(other: Version): Int {
        compareValues(major, other.major).takeIf { it != 0 }?.let { return it }
        compareValues(minor, other.minor).takeIf { it != 0 }?.let { return it }
        compareValues(patch, other.patch).takeIf { it != 0 }?.let { return it }
        if (prerelease.isEmpty() || other.prerelease.isEmpty()) return compareValues(other.prerelease.size.coerceAtMost(1), prerelease.size.coerceAtMost(1))
        for (i in 0 until minOf(prerelease.size, other.prerelease.size)) {
            val a = prerelease[i]
            val b = other.prerelease[i]
            val an = a.toLongOrNull()
            val bn = b.toLongOrNull()
            val c = when {
                an != null && bn != null -> an.compareTo(bn)
                an != null -> -1
                bn != null -> 1
                else -> a.compareTo(b)
            }
            if (c != 0) return c
        }
        return compareValues(prerelease.size, other.prerelease.size)
    }

    companion object {
        private val pattern = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?$")

        fun parse(raw: String?): Version? {
            val m = pattern.matchEntire(raw?.trim()?.removePrefix("v")?.removePrefix("V") ?: return null) ?: return null
            return Version(
                m.groupValues[1].toLong(),
                m.groupValues[2].toLong(),
                m.groupValues[3].toLong(),
                m.groupValues[4].takeIf { it.isNotEmpty() }?.split('.').orEmpty()
            )
        }
    }
}
