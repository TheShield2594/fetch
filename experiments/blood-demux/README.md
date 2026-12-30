# Blood container reader (experiment)

An MP4 and Matroska reader written in [Blood](https://github.com/anomalyco/blood), to see whether
Blood is worth adopting in Fetch. **Nothing here ships**: no app, build or CI job uses this folder.

It reads H.264 and AAC the way ExoPlayer's extractors do (length prefixes become start codes,
samples are copied into recycled 64 KiB segments), and can list a subtitle track's timings.

## Run it

Install Blood 0.0.28 (the installer is on its GitHub page) and ffmpeg, then:

```sh
./compare.sh               # against ffprobe, about 15 s
./compare.sh --exoplayer   # also against Media3 1.8.0; needs a JDK, downloads about 145 MB once
build/blood-demux subs film.mkv 0   # the first subtitle track's times, durations and sizes
```

Set `MAVEN_CENTRAL` to a mirror if Maven Central refuses the download.

## Results (30 December 2026, Blood 0.0.28, x86-64 cloud machine)

Output matches ExoPlayer (counts, keyframes, last timestamp, a hash of every byte) and ffprobe.
ExoPlayer ran on desktop Java with stubbed Android classes, so its numbers on a TV will differ.

| | Blood | ExoPlayer |
|---|---|---|
| 1 min at 80 Mbps, MKV: first run / warm | 79 / 80 ms | 146 / 86 ms |
| 1 hour at low bitrate, MKV: first run / warm | 41 / 35 ms | 171 / 66 ms |
| 1 hour MP4: memory held besides the video buffer | about 3.0 MB (the file's own index) | 8.3 MB |

Subtitle timings from a local, already cached file, against ffprobe:

| | Blood | ffprobe, whole file | ffprobe, as the desktop app runs it |
|---|---|---|---|
| 184 MB, 1 hour | 0.04 s, all 1,100 lines | 0.13 s, all 1,100 lines | 0.07 s, 174 lines |
| 4.8 GB, 8 min | 0.07 s | 1.05 s | the same as the whole file |

Blood maps the file, so its resident memory looks large (up to 3 GB for the 4.8 GB file) although
those are file pages the system can take back. ffprobe stayed under 70 MB.

1,797 damaged files: no hangs and no memory corruption seen. Three MP4s stopped at a bounds check
(exit 101) instead of a clean error (exit 1).

## Where it could be used

The Linux desktop app's subtitle auto-sync (`FfprobeReference`) runs ffprobe when an MKV's index
doesn't list an image subtitle track, and can't help when ffmpeg isn't installed. `subs` prints the
same rows. Before it could replace ffprobe there it needs:

- **Web links.** It reads local files only; most of Fetch's streams are HTTP, with headers.
- **Compressed tracks.** mkvmerge can compress PGS; sizes here are the compressed ones, and the
  app uses sizes to tell a cleared screen from a line.
- A test on real PGS and VobSub files. Only text subtitles have been compared so far.

## Not supported

Seeking, streaming, laced blocks, fragmented MP4, HEVC, encryption, and more than one sample
description per track.

## Before Blood goes in an app

- Desktop: Blood drops its "do not use in production" warning, and the list above is done.
- Android: also 32-bit ARM support. Its only Android target is 64-bit ARM on API 28+, while Fetch
  supports API 24 and 32-bit devices.

Run `compare.sh --exoplayer` on each new Blood release and update the results.
