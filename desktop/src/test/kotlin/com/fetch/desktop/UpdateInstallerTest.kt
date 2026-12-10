package com.fetch.desktop

import com.fetch.desktop.mdblist.FakeReply
import com.fetch.desktop.mdblist.MdbListFakeHttp
import com.fetch.desktop.ui.releaseNotesText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UpdateInstallerTest {
    private val payload = "a fetch package"
    private val payloadSha = java.security.MessageDigest.getInstance("SHA-256").digest(payload.toByteArray()).joinToString("") { "%02x".format(it) }
    private val http = MdbListFakeHttp { _, _ -> FakeReply(200, payload) }
    private val dir = kotlin.io.path.createTempDirectory("fetch-installer").toFile().also { it.deleteOnExit() }
    private val commands = mutableListOf<List<String>>()
    private var exit = 0

    private fun update(sha: String? = payloadSha, kind: String = ".deb", repo: PackageRepo? = null) = AvailableUpdate(
        version = "1.4.0",
        pageUrl = "https://gh/v1.4.0",
        packageUrl = "https://dl/fetch-v1.4.0-linux-amd64$kind",
        notes = null,
        repo = repo,
        packageName = "fetch-v1.4.0-linux-amd64$kind",
        packageSha256 = sha,
        kind = kind
    )

    private fun installer(scope: kotlinx.coroutines.CoroutineScope): UpdateInstaller {
        val updates = UpdateChecker(scope, prefsFile = null, detect = { ".deb" to null })
        return UpdateInstaller(
            scope,
            updates,
            http = http.client,
            cacheDir = File(dir, "cache"),
            run = { commands += it; UpdateInstaller.CommandResult(exit, if (exit == 0) "" else "E: broken") },
            exists = { it != "zypper" },
            root = { null }
        )
    }

    private suspend fun UpdateInstaller.await() {
        kotlinx.coroutines.yield()
        while (busy) kotlinx.coroutines.delay(5)
    }

    @Test
    fun `a checked package installs through pkexec with apt`() = runBlocking {
        val installer = installer(this)
        installer.install(update())
        installer.await()
        assertNull(installer.step)
        val command = commands.single()
        assertEquals(listOf("pkexec", "apt-get", "install", "-y"), command.take(4))
        assertTrue(command.last().endsWith("fetch-v1.4.0-linux-amd64.deb"))
        assertFalse("the download is removed once installed", File(command.last()).exists())
    }

    @Test
    fun `a download that doesn't match its checksum is never installed`() = runBlocking {
        val installer = installer(this)
        installer.install(update(sha = "0".repeat(64)))
        installer.await()
        assertTrue(installer.step is InstallStep.Failed)
        assertEquals(emptyList<List<String>>(), commands)
    }

    @Test
    fun `a closed password prompt fails with the command to run by hand`() = runBlocking {
        exit = 126
        val installer = installer(this)
        installer.install(update(kind = ".rpm"))
        installer.await()
        val failed = installer.step as InstallStep.Failed
        assertEquals("pkexec", commands.single().first())
        assertEquals("dnf", commands.single()[1])
        assertTrue(failed.command!!.startsWith("sudo dnf install "))
    }

    @Test
    fun `an install that follows a repository just runs its upgrade`() = runBlocking {
        val installer = installer(this)
        installer.install(update(repo = PackageRepo.DNF))
        installer.await()
        assertEquals(listOf("pkexec", "dnf", "upgrade", "-y", "--refresh", "fetch"), commands.single())
    }

    @Test
    fun `one click needs a checksum and pkexec`() {
        runBlocking {
            val installer = installer(this)
            assertTrue(installer.canInstall(update()))
            assertFalse("no checksum, no install", installer.canInstall(update(sha = null)))
            assertFalse("a tarball install without a writable folder", installer.canInstall(update(kind = ".tar.gz")))
        }
    }

    @Test
    fun `SHA256SUMS is read in both of sha256sum's forms`() {
        val a = "a".repeat(64)
        val b = "B".repeat(64)
        val sums = UpdateInstaller.parseSums("$a  fetch-v1.4.0-linux-amd64.deb\n$b *fetch-v1.4.0-linux-x86_64.rpm\nnot a line\n")
        assertEquals(a, sums["fetch-v1.4.0-linux-amd64.deb"])
        assertEquals("b".repeat(64), sums["fetch-v1.4.0-linux-x86_64.rpm"])
        assertEquals(2, sums.size)
    }

    @Test
    fun `the manual command fits the package and the folder it was saved in`() {
        assertEquals("sudo apt install ~/Downloads/fetch-v1.4.0-linux-amd64.deb", UpdateChecker.manualInstallCommand(update(), "~/Downloads"))
        assertEquals("sudo zypper install ./fetch-v1.4.0-linux-amd64.rpm", UpdateChecker.manualInstallCommand(update(kind = ".rpm"), hasDnf = false))
        assertEquals("sudo pacman -U ./fetch-v1.4.0-linux-amd64.pkg.tar.zst", UpdateChecker.manualInstallCommand(update(kind = ".pkg.tar.zst")))
        assertNull(UpdateChecker.manualInstallCommand(update(kind = ".tar.gz")))
        assertEquals(PackageRepo.APT.upgradeCommand, UpdateChecker.manualInstallCommand(update(repo = PackageRepo.APT)))
        assertEquals("'/home/a b/x.deb'", UpdateChecker.shellQuote("/home/a b/x.deb"))
    }

    @Test
    fun `the RPM repository is found in dnf and zypper repo files, unless disabled`() {
        val repo = "[fetch]\nname=Fetch\nbaseurl=https://theshield2594.github.io/fetch/rpm\nenabled=1\ngpgcheck=1\n"
        assertTrue(UpdateChecker.rpmRepoConfigured(listOf(repo)))
        assertFalse(UpdateChecker.rpmRepoConfigured(listOf(repo.replace("enabled=1", "enabled=0"))))
        assertFalse(UpdateChecker.rpmRepoConfigured(listOf("[fedora]\nbaseurl=https://example.org\n")))
        assertTrue(UpdateChecker.rpmRepoConfigured(listOf("[fedora]\nbaseurl=https://example.org\nenabled=0\n\n$repo")))
    }

    @Test
    fun `GitHub's asset digest becomes the package checksum`() {
        val release = UpdateChecker.Release(
            tag_name = "v1.4.0",
            html_url = "https://gh/v1.4.0",
            body = "## Highlights\n- One-click updates",
            assets = listOf(
                UpdateChecker.Asset("fetch-v1.4.0-linux-amd64.deb", "https://dl/deb", digest = "sha256:ABC"),
                UpdateChecker.Asset("SHA256SUMS", "https://dl/sums")
            )
        )
        val update = UpdateChecker.pick(listOf(release), "1.3.0", beta = false, kind = ".deb")!!
        assertEquals("abc", update.packageSha256)
        assertEquals("https://dl/sums", update.sumsUrl)
        assertEquals("One-click updates", update.notes)
        assertEquals(
            "Faster start",
            UpdateChecker.summary("## Website and server\n\nDocker images\n- Web thing\n\n## What's Changed\n* **Faster** start by @someone in https://github.com/x/pull/1\n")
        )
        assertEquals("Highlights\n• One-click updates", releaseNotesText(update.releaseNotes))
    }

    @Test
    fun `a build replaced on disk is found by the new jar's version`() {
        val app = File(dir, "lib/app").apply { mkdirs() }
        val running = File(app, "desktop-1.3.0.jar")
        assertNull("nothing changed while the running jar is there", InstalledBuild.replacedBy("1.3.0", running.also { jar("1.3.0", it) }))
        running.delete()
        jar("1.4.0", File(app, "desktop-1.4.0.jar"))
        assertEquals("1.4.0", InstalledBuild.replacedBy("1.3.0", running))
    }

    private fun jar(version: String, file: File) {
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("fetch-desktop.properties"))
            zip.write("version=$version\n".toByteArray())
            zip.closeEntry()
        }
    }
}
