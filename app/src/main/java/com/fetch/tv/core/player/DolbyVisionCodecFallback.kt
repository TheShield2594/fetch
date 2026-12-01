package com.fetch.tv.core.player

import android.media.MediaCodec
import android.media.MediaCodecList
import android.os.Build
import android.util.Log
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo

/**
 * Finds Dolby Vision hardware decoders that exist on the device but don't
 * advertise Profile 8 in their profileLevels array.
 *
 * Problem: devices like the Xiaomi Mi Box S have a working DV decoder
 * (c2.amlogic.dolby-vision.dvhe.decoder) that handles video/dolby-vision
 * but only advertises Profile 7 support. When libdovi rewrites DV7 RPUs
 * to DV8.1, ExoPlayer's standard codec selector rejects this decoder
 * because Profile 8 isn't in its advertised profile list. Result: fallback
 * to the generic HEVC decoder, giving HDR10 instead of DV.
 *
 * Solution: when CONVERT_TO_DV81 is active and the standard selector
 * returns no decoders for video/dolby-vision, query MediaCodecList
 * directly (ignoring profile) and return any DV-capable decoder with
 * its real capabilities. The hardware accepts the DV8.1 stream even
 * though it doesn't advertise Profile 8.
 *
 * Safety: we use the decoder's actual [android.media.MediaCodecInfo.CodecCapabilities]
 * from the platform (never null), and optionally verify the decoder can be
 * instantiated via [MediaCodec.createByCodecName] before returning it.
 *
 * Integration point: call [findDvDecodersIgnoringProfile] from your custom
 * [androidx.media3.exoplayer.mediacodec.MediaCodecSelector] when the
 * standard selector returns empty for video/dolby-vision AND the DV7
 * handling mode is CONVERT_TO_DV81.
 */
@UnstableApi
object DolbyVisionCodecFallback {

    private const val TAG = "DvCodecFallback"

    /**
     * Returns Media3 [MediaCodecInfo] entries for every hardware decoder that
     * handles `video/dolby-vision`, regardless of which DV profiles it advertises.
     *
     * Each returned entry uses the decoder's **real** [android.media.MediaCodecInfo.CodecCapabilities]
     * from the platform — not null, not fabricated. This is safe: the decoder
     * genuinely exists and supports the MIME type; we're only bypassing
     * ExoPlayer's profile-level check because the hardware can handle DV8.1
     * even though it doesn't say so in its advertisement.
     *
     * Returns an empty list if no DV decoder exists or on any error.
     */
    fun findDvDecodersIgnoringProfile(): List<MediaCodecInfo> {
        return runCatching {
            val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val results = mutableListOf<MediaCodecInfo>()

            for (info in codecList.codecInfos) {
                if (info.isEncoder) continue

                val supportsDv = info.supportedTypes.any { type ->
                    type.equals(DV_MIME, ignoreCase = true)
                }
                if (!supportsDv) continue

                val caps = runCatching {
                    info.getCapabilitiesForType(DV_MIME)
                }.getOrNull()
                if (caps == null) {
                    Log.w(TAG, "Skipping ${info.name}: getCapabilitiesForType returned null")
                    continue
                }

                if (!probeCodecInstantiation(info.name)) {
                    Log.w(TAG, "Skipping ${info.name}: probe instantiation failed")
                    continue
                }

                val flags = if (Build.VERSION.SDK_INT >= 29) {
                    DvCodecFlags(info.isHardwareAccelerated, info.isSoftwareOnly, info.isVendor)
                } else {
                    dvCodecFlagsFromName(info.name)
                }
                val isHardwareAccelerated = flags.hardwareAccelerated
                val isSoftwareOnly = flags.softwareOnly
                val isVendor = flags.vendor

                // Media3 1.9+ uses a 9-parameter newInstance. If your version
                // uses 7 parameters, remove the last two (forceDisableAdaptive,
                // forceSecure) arguments.
                val media3Info = MediaCodecInfo.newInstance(
                    /* name= */ info.name,
                    /* mimeType= */ DV_MIME,
                    /* codecMimeType= */ DV_MIME,
                    /* capabilities= */ caps,
                    /* hardwareAccelerated= */ isHardwareAccelerated,
                    /* softwareOnly= */ isSoftwareOnly,
                    /* vendor= */ isVendor,
                    /* forceDisableAdaptive= */ false,
                    /* forceSecure= */ false
                )

                Log.i(TAG, "Found hidden DV decoder: ${info.name} (hw=$isHardwareAccelerated)")
                results.add(media3Info)
            }
            results
        }.getOrElse { e ->
            Log.e(TAG, "Error probing DV decoders", e)
            emptyList()
        }
    }

    /**
     * Verifies that a codec can actually be instantiated by the platform.
     * Creates and immediately releases. Returns true if the codec is usable.
     *
     * This catches cases where a decoder is listed in MediaCodecList but the
     * firmware refuses to create it (seen on some Chinese Amlogic ROMs with
     * incomplete DV licensing).
     */
    // Whether a codec can be created does not change while the app runs, and creating a hardware
    // codec on every selector call is slow and can briefly hold a decoder another app needs.
    private val instantiationProbe = SuccessOnlyProbeCache(::probeCodecInstantiationUncached)

    private fun probeCodecInstantiation(componentName: String): Boolean = instantiationProbe.isUsable(componentName)

    private fun probeCodecInstantiationUncached(componentName: String): Boolean {
        return runCatching {
            val codec = MediaCodec.createByCodecName(componentName)
            codec.release()
            true
        }.getOrElse { e ->
            Log.w(TAG, "Codec probe failed for $componentName: ${e.message}")
            false
        }
    }

    private const val DV_MIME = MimeTypes.VIDEO_DOLBY_VISION
}
/** What Media3 needs to know about a decoder besides its capabilities. */
internal data class DvCodecFlags(val hardwareAccelerated: Boolean, val softwareOnly: Boolean, val vendor: Boolean)

/**
 * Below API 29 the platform doesn't say whether a decoder is hardware, software-only or the
 * vendor's: Google's own `OMX.google.` decoders are software, everything else is taken as the
 * vendor's hardware decoder.
 */
internal fun dvCodecFlagsFromName(name: String): DvCodecFlags {
    val google = name.startsWith("OMX.google.", ignoreCase = true)
    return DvCodecFlags(hardwareAccelerated = !google, softwareOnly = google, vendor = !google)
}

/**
 * Remembers which codecs could be created. Only successes are kept: a codec can be briefly
 * unavailable (held by another app), and keeping that failure would hide the decoder until the
 * process restarts.
 */
internal class SuccessOnlyProbeCache(private val probe: (String) -> Boolean) {
    private val usable = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    fun isUsable(name: String): Boolean {
        if (usable[name] == true) return true
        val ok = probe(name)
        if (ok) usable[name] = true
        return ok
    }
}
