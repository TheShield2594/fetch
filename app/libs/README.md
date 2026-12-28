# Prebuilt AARs

These binaries are checked in because they need a native toolchain (NDK, CMake, FFmpeg and codec
sources) that the normal build doesn't have. They are built from the Media3 decoder extensions and
must match the app's Media3 version (`media3` in `gradle/libs.versions.toml`, 1.8.0 at the time of
writing).

| File                              | Source                                                                 | SHA-256                                                            |
|-----------------------------------|------------------------------------------------------------------------|--------------------------------------------------------------------|
| `lib-decoder-av1-release.aar`     | `androidx/media` 1.8.0 `libraries/decoder_av1` with libgav1 `a0774c7` (`main`, December 2026) | `0a18aa924267d62fcc92beef5b5e4a3bae1b96e639821ebec9292aa710225e55` |
| `lib-decoder-ffmpeg-release.aar`  | `ffmpeg-decoder-downmix/` in this repo, with FFmpeg 7.1.6 (decoders below) | `450c4afedbf3434484dae07a390c5a2d1165b83f1d66538d43dbbbdad9aae7dd` |
| `lib-decoder-iamf-release.aar`    | `androidx/media` 1.8.0 `libraries/decoder_iamf` with `AOMediaCodec/libiamf` `4826ee2`; natives rebuilt for 16 KB pages (#663) | `db3c1dfc3966a8ac518cc6763695a58777a3c1c67853b44b3717befc2fc5bb0b` |
| `lib-decoder-mpegh-release.aar`   | `androidx/media` 1.8.0 `libraries/decoder_mpegh` with Fraunhofer mpeghdec r4.0.1 | `f8f768a82b588ad45735026424bb7c820dac3ed34633c78b7ed0a1eca3e204f0` |
| `nextlib-mediainfo-local.aar`     | [nextlib](https://github.com/anilbeesetti/nextlib) `v1.9.1-0.11.0` (`302adbf`) `mediainfo`, with FFmpeg 6.1.7 and mbedTLS 3.6.8 linked statically; see below | `1c8e0d0efb46f11734b28f3b1e637abf1ebcd6d4140e84f2b32249652225ac52` |

Every one has a script that builds its native libraries from pinned sources:

| Script | Libraries |
|---|---|
| `scripts/rebuild_media3_decoders.sh` | AV1, FFmpeg, MPEG-H |
| `scripts/rebuild_iamf_natives.sh` | IAMF |
| `scripts/rebuild_nextlib_mediainfo.sh` | nextlib media info |

The scripts keep the AARs' Java classes, which are those of the sources in the table. When you
rebuild one, change its pins in the script, and its row and checksum here (`sha256sum app/libs/*.aar`).

FFmpeg and mbedTLS read whatever file or address is played, so keep both FFmpegs and mbedTLS on the
newest release of a series that still gets security fixes (https://ffmpeg.org/security.html).

`USE_LOCAL_FFMPEG_DECODER=true` builds the FFmpeg extension from `ffmpeg-decoder-downmix/` instead
of using the prebuilt AAR.

## AV1, FFmpeg and MPEG-H

These were added without their sources recorded (#1728). `scripts/rebuild_media3_decoders.sh` rebuilds
them and compares the result with the AARs here. Every library came out the same on all four ABIs,
except for the build ID and the compiler's name. Since then all three have moved to newer sources,
because they read whatever is played: FFmpeg from 7.0 to 7.1.6, libgav1 from v0.20.0 to a commit on
its `main` branch (it has had no release since), and mpeghdec from r2.0.0 to r4.0.1 (#1739).

- Don't go back to a `cpu_features` older than v0.10.0. With v0.9.0 the AV1 decoder was compiled to
  answer "Neon is not supported" on every arm64 device.
- mpeghdec r4 can prefix its symbols so that it links beside libfdk-aac. The script turns that off:
  nothing here links libfdk-aac, and the prefix header isn't found when mpeghdec is built as a
  subproject, as Media3 does.
- `Av1DecodeTest` decodes a clip, but CI's emulators are x86, so run it on an arm64 device after
  rebuilding.

## FFmpeg extension

The binary FFmpeg extension was built with the following decoders:

```
ENABLED_DECODERS=(vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca mlp truehd)
```

Its Java and JNI source, and how to build it as part of the app, are in `ffmpeg-decoder-downmix/`.

## nextlib media info

`scripts/rebuild_nextlib_mediainfo.sh` is the whole recipe for `nextlib-mediainfo-local.aar`: it
downloads the sources, checks them against their recorded checksums, and builds them with NDK r25c.
nextlib is GPL 3.0, so this, with the sources it names, is what someone asking for the source of the
library in the APK needs.

- There is no patch to nextlib's code. Its C++ is compiled as published, and the Java classes are byte
  for byte those of the `1.9.1-0.11.0` release on Maven Central.
- What differs is the linking: FFmpeg and mbedTLS are inside `libmediainfo.so`, because mpv ships its
  own `libavcodec.so` and an APK can hold only one. The published release can't be used for that reason.
- FFmpeg is configured as in nextlib's `ffmpeg/setup.sh`, but static, with its own VP8 and VP9
  decoders instead of libvpx, and with `--disable-asm`. The flags are in the script.
- The build is reproducible: running the script again gives the checksum in the table.

The library was first added without any of this (#1728). The sources were identified from the
version strings and paths in the original binary, and libraries rebuilt from them exported exactly the
same symbols as the original on all four ABIs. FFmpeg and mbedTLS were then moved from 6.0 and 3.4.1
to releases that get security fixes. `MediaInfoProbeTest` checks the result on an emulator.

## 16 KB pages

Every 64-bit native library has to be linked for 16 KB memory pages, or a 16 KB-page device (some
Android 15+ phones, Google TV from Android 16) refuses to load it (#663). CI runs
`scripts/check_16kb_alignment.py` on the release APK; run it on an AAR before checking it in:

```
python3 scripts/check_16kb_alignment.py app/libs/*.aar
```

A library that fails has to be relinked with `-Wl,-z,max-page-size=16384` (the NDK's default from
r28 on). Raising the alignment field in the ELF header alone isn't enough: the segments' offsets
have to line up with it too.
