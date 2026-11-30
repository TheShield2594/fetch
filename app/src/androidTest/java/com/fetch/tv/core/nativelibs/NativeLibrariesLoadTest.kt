package com.fetch.tv.core.nativelibs

import android.util.Log
import androidx.media3.decoder.av1.Gav1Library
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.decoder.iamf.IamfLibrary
import androidx.media3.decoder.mpegh.MpeghLibrary
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every native library the APK ships loads on this device (#685).
 *
 * On a 16 KB-page device a library whose LOAD segments are only 4 KB-aligned fails in `dlopen`.
 * `scripts/check_16kb_alignment.py` checks the files at build time; this checks the device
 * actually loads them. Libraries stay inside the APK (`useLegacyPackaging = false`), so they are
 * listed from the installed APKs rather than from `nativeLibraryDir`.
 */
@RunWith(AndroidJUnit4::class)
class NativeLibrariesLoadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun enabled() = NativeSmoke.assumeEnabled()

    @Test
    fun runsOnTheExpectedPageSize() {
        val expected = NativeSmoke.expectedPageSize ?: return
        assertEquals("Device page size", expected, NativeSmoke.pageSize)
    }

    @Test
    fun everyBundledLibraryLoads() {
        val libraries = bundledLibraries()
        assertTrue("No native libraries found in the installed APKs", libraries.isNotEmpty())
        Log.i(TAG, "Page size ${NativeSmoke.pageSize}; loading ${libraries.size} libraries: $libraries")

        val failures = libraries.mapNotNull { name ->
            runCatching { System.loadLibrary(name) }
                .exceptionOrNull()
                ?.let { "lib$name.so: ${it.message}" }
        }
        assertTrue("Libraries that failed to load:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun decoderExtensionsAreAvailable() {
        // The decoder AARs ship arm64-v8a and x86_64 only.
        if (!NativeSmoke.is64Bit) return
        val unavailable = buildList {
            if (!Gav1Library.isAvailable()) add("AV1 (libgav1JNI)")
            if (!IamfLibrary.isAvailable()) add("IAMF (libiamf, libiamfJNI)")
            if (!MpeghLibrary.isAvailable()) add("MPEG-H (libmpeghJNI)")
            if (!FfmpegLibrary.isAvailable()) add("FFmpeg (libffmpegJNI)")
        }
        assertTrue("Decoder extensions not available: $unavailable", unavailable.isEmpty())
    }

    /** Library names (no `lib` prefix or `.so`) for the ABI the app was installed with. */
    private fun bundledLibraries(): List<String> {
        val info = context.applicationInfo
        val apks = listOfNotNull(info.sourceDir) + info.splitSourceDirs.orEmpty()
        val byAbi = apks.flatMap { path ->
            ZipFile(path).use { zip ->
                zip.entries().asSequence()
                    .map { it.name }
                    .mapNotNull { LIB_ENTRY.matchEntire(it)?.destructured }
                    .map { (abi, name) -> abi to name }
                    .toList()
            }
        }.groupBy({ it.first }, { it.second })
        val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull { it in byAbi } ?: return emptyList()
        return byAbi.getValue(abi).distinct().sorted()
    }

    private companion object {
        const val TAG = "NativeLibrariesLoadTest"
        val LIB_ENTRY = Regex("""lib/([^/]+)/lib([^/]+)\.so""")
    }
}
