# Prebuilt AARs

These binaries are checked in because they need a native toolchain (NDK, CMake, FFmpeg and codec
sources) that the normal build doesn't have. They are built from the Media3 decoder extensions and
must match the app's Media3 version (`media3` in `gradle/libs.versions.toml`, 1.8.0 at the time of
writing).

| File                              | Source                                                                 | SHA-256                                                            |
|-----------------------------------|------------------------------------------------------------------------|--------------------------------------------------------------------|
| `lib-decoder-av1-release.aar`     | `androidx/media` `libraries/decoder_av1`                               | `e4f929a8132fdd2e9f8f65ad731c5e27f9251eced72aab3138e4520ab0e13e5f` |
| `lib-decoder-ffmpeg-release.aar`  | `androidx/media` `libraries/decoder_ffmpeg` with the JNI in `ffmpeg-decoder-downmix/`; natives rebuilt from FFmpeg 7.1.6 (`bfc1195`, decoders below) | `d256d4382043c1160977faaefc8a6aa5a3f3efb3c34c8ed1d2bc3c77d715a8e7` |
| `lib-decoder-iamf-release.aar`    | `androidx/media` 1.8.0 `libraries/decoder_iamf` with `AOMediaCodec/libiamf` `4826ee2`; natives rebuilt for 16 KB pages (#663) | `db3c1dfc3966a8ac518cc6763695a58777a3c1c67853b44b3717befc2fc5bb0b` |
| `lib-decoder-mpegh-release.aar`   | `androidx/media` `libraries/decoder_mpegh`                             | `e21884ef2f0e88b97a6baa0442d3e63696d64fd6743c30675661501d9079b114` |
| `nextlib-mediainfo-local.aar`     | Local fork of [nextlib](https://github.com/anilbeesetti/nextlib)'s `mediainfo` module; natives rebuilt from nextlib `edc237a` with FFmpeg 6.1.7 (`64f0876`) and Mbed TLS 3.6.8 (`82e6999`) linked statically | `c2f6c44cc98d9112cfbc1aebdca376fa04bf46d46d279f5518227f1b151bb87b` |

The upstream commit each was built from was not recorded when they were added, except the IAMF,
FFmpeg and nextlib ones, whose native libraries were rebuilt with
`scripts/rebuild_iamf_natives.sh`, `scripts/rebuild_ffmpeg_natives.sh` and
`scripts/rebuild_mediainfo_natives.sh` (their Java classes are the original ones). When you rebuild
one, put the source commit next to it here and update its checksum (`sha256sum app/libs/*.aar`).

`USE_LOCAL_FFMPEG_DECODER=true` builds the FFmpeg extension from `ffmpeg-decoder-downmix/` instead
of using the prebuilt AAR.

## FFmpeg extension

The binary FFmpeg extension was built with the following decoders:

```
ENABLED_DECODERS=(vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca mlp truehd)
```

FFmpeg reads whatever file is played, so keep it on the newest release of a series
[FFmpeg still fixes](https://ffmpeg.org/security.html). To move it, change `FFMPEG_TAG` and
`FFMPEG_COMMIT` in the script, run it, and update the table above:

```
ANDROID_NDK_HOME=/path/to/ndk scripts/rebuild_ffmpeg_natives.sh
```

It replaces only the native libraries, and stops if they don't export what the AAR's Java classes
call. After a change to those classes, build the whole AAR from `ffmpeg-decoder-downmix/` (its README
says how).

## nextlib mediainfo

Frame rate matching (off by default) opens the video's address with it, so its FFmpeg and Mbed TLS
have to be kept on supported releases as well, the same way:

```
ANDROID_NDK_HOME=/path/to/ndk scripts/rebuild_mediainfo_natives.sh
```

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
