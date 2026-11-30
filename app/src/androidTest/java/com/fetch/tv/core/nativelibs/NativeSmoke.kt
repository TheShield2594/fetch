package com.fetch.tv.core.nativelibs

import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue

/**
 * The native smoke tests (#685) run only in the page-size smoke workflow
 * (`.github/workflows/page-size-smoke.yml`), which passes `nativeSmoke=true`. The required
 * instrumented job runs on a 32-bit x86 TV image that the decoder AARs ship no libraries for,
 * so there they skip themselves, like the MDBList live tests.
 */
internal object NativeSmoke {
    private val arguments get() = InstrumentationRegistry.getArguments()

    fun assumeEnabled() {
        assumeTrue(
            "Native smoke tests run only with the nativeSmoke=true instrumentation argument",
            arguments.getString("nativeSmoke") == "true"
        )
    }

    /** The page size the workflow booted, e.g. 16384 on a `*_ps16k` image; null when not given. */
    val expectedPageSize: Long? get() = arguments.getString("expectedPageSize")?.toLongOrNull()

    val pageSize: Long get() = Os.sysconf(OsConstants._SC_PAGESIZE)

    val is64Bit: Boolean get() = android.os.Process.is64Bit()
}
