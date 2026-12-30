# Low-end performance baseline

Fetch has to stay smooth on 1.5–2 GB streaming sticks. This page says how to measure
that, and holds the numbers once they are measured. Tracking issue: #13.

Target devices (`minSdk` is 24, so Fire OS 5, API 22, is not supported):

| Device | RAM | Android | Why |
|---|---|---|---|
| Fire TV Stick Lite, or a Fire TV Stick (2nd gen) updated to Fire OS 6 | 1 GB / 1 GB | Fire OS 6–7 (API 25–28) | The weakest common device Fetch installs on |
| Chromecast with Google TV HD | 1.5 GB | Android TV 12 (API 31) | The weakest Google TV device |

Fire OS 5 (API 22) cannot install Fetch: `minSdk` is 24 (`app/build.gradle.kts`).

## What is already in place

- Coil memory cache scales with RAM (15/20/25 %), with an optional RGB565 mode.
- Image disk cache sized to free storage: 5 % of free space plus the current footprint,
  32–200 MB (#44).
- Startup deferral (#44): TV channel sync, server projection and the matcher start from a
  main-looper idle handler, after the first frame.
  The website sync (`FetchWebsiteSyncService`) is injected lazily and starts its pass when
  `MainActivity` asks for one.
- Posters are requested at their displayed size. The ambient slideshow logo is capped at
  460×150 dp (#44).
- Playback buffers are capped by `MemoryBudget` (`ui/screens/settings/MemoryBudget.kt`).
  Heaps under 512 MB are the low-RAM tier: the buffer gets 65 % of the heap, less a 210 MB
  reserve for UI, decoders and caches, and stream chunks are capped at 16 MB.
- The artwork memory cache is held to 16 MB while a player is open on devices with up to 3 GB of
  RAM, and gets its full size back afterwards (`core/memory/PlaybackImageCacheCap.kt`).
- Baseline profiles (`baselineprofile/`), at most 3 home catalog loads at once, and decoder
  probing for stream ranking off the main thread.

## 1. Cold start

There are two ways to measure it. Use both on each device:

```sh
# Any adb device, release build installed: `am start -W` TotalTime, 10 runs, median.
scripts/perf_baseline.sh cold-start 10

# Macrobenchmark (API 28+): time to initial display and to fully drawn, with and without
# the baseline profile. Results land in baselineprofile/build/outputs/.
scripts/perf_baseline.sh benchmark
```

The Macrobenchmark is `baselineprofile/src/main/java/com/fetch/tv/baselineprofile/StartupBenchmark.kt`.
Fire OS 6 sticks are below API 28, so on those only `cold-start` works.

To show what #44's startup deferral bought, measure a build of the commit before #44 and a
build of the current `main`, on the same device, back to back.

Before every run:

- Install a release build (`./gradlew :app:assembleRelease`), not debug.
- Complete onboarding, add the default addons and let the home screen load once.
- Reboot, wait about two minutes for the device to settle, then measure.
- Leave the device on mains power with no other apps running.

### Results

Record the build commit and device firmware with each row. These cells stay empty until
someone measures on real hardware. They are not estimates.

| Device | Build | `am start -W` median | TTID (no profile) | TTID (profile) | Notes |
|---|---|---|---|---|---|
| Fire TV Stick Lite | pre-#44 | | n/a (API < 28) | n/a | |
| Fire TV Stick Lite | main | | n/a (API < 28) | n/a | |
| Chromecast with Google TV HD | pre-#44 | | | | |
| Chromecast with Google TV HD | main | | | | |

## 2. Baseline profile

The committed profiles (`app/src/main/generated/baselineProfiles/`) were recorded on Fetch
itself, on an Android TV 14 (API 34) emulator in CI, at commit `0351159` on 2026-11-10:

| File | Rules | For `com/fetch/tv` | Holds |
|---|---|---|---|
| `baseline-prof.txt` | 45,550 | 14,799 | Onboarding, Home, Home scrolling, a detail page |
| `startup-prof.txt` | 38,617 | 11,797 | Cold launch to the first Home frames |

The start-up profile is 85 % of the baseline profile, not a small fraction of it: launch to
Home runs most of the code the journey runs. What it leaves out is the detail page (9 rules
against 1,144), onboarding and scrolling. The profiles have no filter, so they also cover the
library code on those paths (Kotlin, coroutines, OkHttp, Compose).

The journey does not press Play, because a fresh install has no stream addon, so the fetching
panel and the player are not in the profile. Stream ranking and the phone hub are, as far as
launch and the first-run wizard run them.

### Regenerating

Run the **Baseline profile** workflow (Actions → Baseline profile → Run workflow) on your
branch. It records both profiles on the emulator, runs the check below, and uploads:

- `baseline-profiles`: the two files to commit under `app/src/main/generated/baselineProfiles/`.
- `journey-diagnostics`: one log line and up to 20 screenshots of where the journey went.
- `benchmark-results`: `StartupBenchmark` on the same emulator, summarised on the run page.

Or record on your own device or emulator (API 33+, or a rooted `userdebug` one on API 28–32,
with a fresh install):

```sh
scripts/perf_baseline.sh generate-profile   # runs :app:generateBaselineProfile
scripts/perf_baseline.sh check-profile
git add app/src/main/generated/baselineProfiles/
```

Regenerate after a change to start-up, Home or the detail page, and before a release.

### The check

`scripts/check_baseline_profiles.py` runs in CI on every pull request and fails when:

- `startup-prof.txt` is identical to `baseline-prof.txt`, or more than 90 % of its size;
- either file has too few rules for the screens the journey visits (Home, detail, the
  wizard, navigation), which is what a journey stuck in onboarding produces;
- more than 2 % of the Fetch rules name packages that are not in the source tree, which is
  what a profile recorded on other code looks like.

### The journey

The generator (`BaselineProfileGenerator.kt`) runs in English and records two profiles. The
app journey goes through first-run onboarding with the D-pad ("Continue without account", then
"Skip for now" or "Continue" on each first-run wizard step, then "Advanced", or "Skip for now"
if that card can't be reached, either of which opens Home),
scrolls Home and opens a title; it feeds the baseline profile only. The onboarding steps live in
`Journeys.kt`, shared with the benchmarks. Startup then records a cold launch to Home on its
own, which is all the start-up profile should hold.

Each step logs the focused control and the texts on screen under the `FetchJourney` tag and
saves a screenshot to `/sdcard/Download/fetch-journey`. If onboarding labels or wizard steps
change and the check starts failing, read those first, then update `Journeys.kt`:

```sh
adb logcat -d -s FetchJourney
adb pull /sdcard/Download/fetch-journey
```

### Profile against no profile

`StartupBenchmark` on the CI emulator, release build with R8, 10 cold starts each. An x86
emulator on a shared runner is noisy, so this only shows the direction. The device rows in
section 1 are still empty.

| Compilation | TTID min | TTID median | TTID max |
|---|---|---|---|
| `None` | 806 ms | 1,111 ms | 1,197 ms |
| `Partial(Require)` (baseline profile) | 894 ms | 1,007 ms | 1,581 ms |

The median is 9 % lower with the profile; the minimum and maximum are not, so this run does
not prove a gain. Measure on a device with `scripts/perf_baseline.sh benchmark`, or on an
emulator with `scripts/perf_baseline.sh benchmark-emulator`.

On an unrooted device below API 34, Macrobenchmark reinstalls the app to reset its
compilation, which erases the app's data. `StartupBenchmark` then times a fresh install's
first screen (sign-in), not Home, and the set-up from "Before every run" in section 1 is gone
afterwards. Use a device you don't mind setting up again, or one on API 34+, and note in the
results which first screen was timed.

### StartupBenchmark and a process that comes back

On the CI emulator `StartupBenchmark` once failed with "Package com.fetch.tv must not be
running prior to cold start!" and passed on the same code in the next run (#461).

What Macrobenchmark 1.4.1 does before each `StartupMode.COLD` iteration, in order: the
`setupBlock`, then `dropShaderCache()`, which on a user build is an explicit broadcast to the
app's `ProfileInstallReceiver` and so starts the app's process, then `am force-stop`, then a
page-cache drop that can take a few seconds, then the check. Anything that starts the process
again in that window fails the whole test.

What in Fetch could start a force-stopped process:

- Not the boot receiver (`TvChannelBootReceiver`, `BOOT_COMPLETED` and
  `INITIALIZE_PROGRAMS`): implicit broadcasts are not delivered to a stopped package.
- Not the TV channel job or `AppRestarter`'s alarm: force-stop cancels jobs and alarms. The
  legacy periodic channel job is cancelled at start-up.
- Not `ExternalPlaybackKeepAliveService`: it only runs during external playback.
- Possibly `GlobalSearchProvider`: it is exported for the TV's system search, and a provider
  query does start a stopped app. Home is in front during set-up, so a search or launcher
  query against it is the most likely outside cause.
- Possibly the system itself: the profile-installer broadcast is the first thing that wakes
  the app each iteration, and a late delivery after the force-stop would look the same.

The cause is not confirmed: it did not reproduce in the run that passed, and it needs an
emulator to watch. So the benchmark now prepares the cold start itself (same steps, same
order, `startupMode = null`, which the startup metric reads as cold), checks after the
page-cache drop, and if the process is back it logs the ActivityManager "Start proc … for …"
line under the `FetchBenchmark` tag and kills it again, up to three times. The Baseline
profile workflow keeps those lines as `benchmark-process-starts.txt` and in the run summary,
so the next run that hits it names the component. Write the answer here when it does.

Five Baseline profile runs in a row on PR #481's code (run 43031270892, attempts 1–5,
2026-11-11, CI emulator, release build with R8, 10 cold starts per test), all passed:

| Run | TTID median, `Partial(Require)` | TTID median, `None` | Slowest, `Partial(Require)` |
|---|---|---|---|
| 1 | 902 ms | 847 ms | 1,182 ms |
| 2 | 1,041 ms | 1,093 ms | 2,513 ms |
| 3 | 741 ms | 779 ms | 1,751 ms |
| 4 | 939 ms | 951 ms | 1,820 ms |
| 5 | 687 ms | 708 ms | 1,402 ms |

The profile's median is lower in four of five runs, but by little, and its slowest starts are
the slowest of all; on the emulator that is noise, not a result. These runs don't show whether
the re-kill above was needed from the job log alone; the `FetchBenchmark` lines go to each
run's summary and `benchmark-results` artifact.

Run 5's `benchmark-process-starts.txt` (the only attempt whose artifact the API still lists)
has no `FetchBenchmark` line, so the re-kill never ran. Every start of `com.fetch.tv` it
records has one of two reasons:

| Reason (ActivityManager "Start proc … for …") | Count | When |
|---|---|---|
| `next-top-activity` (the measured launch) | 20 | 10 per test, 4–5 s apart |
| `broadcast {com.fetch.tv/androidx.profileinstaller.ProfileInstallReceiver}` | 5 | 3 before the first test, 2 before the second |

Nothing in Fetch woke the process: no search provider query, boot receiver, job or service.
Inside a test every start is a measured launch, so the app does not restart itself in the
background, and the background wake-ups item in the audit is not involved.

**Likely cause (not confirmed):** the only starts outside the measured launches are
Macrobenchmark's own profile-installer broadcasts, sent while it sets up each test's
compilation. Two land just before the second test (17:45:23.8 and 17:45:24.6, first launch
at 17:45:26.1), which is where the original failure happened: the first iteration of
`coldStartWithoutProfile`. A broadcast delivered just after the force-stop brings the process
back before the check. That is the tooling, not Fetch, and the cold-start setup above
absorbs it. To confirm, a run that hits it will log a `FetchBenchmark` line whose last
"Start proc" names `ProfileInstallReceiver`.

To look by hand:

```sh
# Force-stop, wait 5 s, then report whether the process came back and what started it.
scripts/perf_baseline.sh restart-check 5
```

## 3. Heap with Custom Network / Custom Buffers

This relates to the inherited player memory reports in NuvioMedia/NuvioTV#3945. On each device:

1. Settings → Playback → Buffer & Network. Note the defaults, then turn on Custom Playback
   Buffers and Custom Network, and set the target buffer to the slider maximum.
2. Play a high-bitrate file (a 4K HEVC remux of 50 GB or more) for 10 minutes, then seek
   forward and back a few times.
3. Take snapshots while it plays, and once more after going back to Home:

   ```sh
   scripts/perf_baseline.sh heap cgtv-defaults
   scripts/perf_baseline.sh heap cgtv-custom-max
   scripts/perf_baseline.sh heap cgtv-after-exit
   ```

4. Check that:
   - Java Heap stays under `MemoryBudget.budgetMb` plus the 210 MB reserve on the low-RAM
     tier, and never reaches the heap limit. Fetch sets `largeHeap`, so the limit is
     `adb shell getprop dalvik.vm.heapsize`.
   - `adb logcat | grep -iE "OutOfMemory|lowmemorykiller|am_kill.*com.fetch.tv"` shows no
     kills during playback.
   - Memory after exit drops back to about the pre-playback level, so player buffers are
     released.

Record the numbers here:

| Device | Mode | Java Heap (MB) | Native Heap (MB) | Total PSS (MB) | Killed / OOM? |
|---|---|---|---|---|---|
| | Defaults | | | | |
| | Custom, max buffer | | | | |
| | After exit to Home | | | | |

## 4. Frame timing

Measure on each API 28+ device, release build, same preparation as cold start:

```sh
# Home scrolling and opening a detail page, with the baseline profile.
# Results land in baselineprofile/build/outputs/.
scripts/perf_baseline.sh frames
```

The Macrobenchmark is `baselineprofile/src/main/java/com/fetch/tv/baselineprofile/FrameTimingBenchmark.kt`.
It reports `frameDurationCpuMs` and `frameOverrunMs` at P50/P90/P95/P99; a positive overrun is a
missed frame. Play → fetching panel → first frame needs real streams, so measure it by hand:

```sh
adb shell dumpsys gfxinfo com.fetch.tv reset
# Press Play on a title, wait for the first video frame, then:
adb shell dumpsys gfxinfo com.fetch.tv | grep -E "Total frames|Janky frames|percentile"
```

On Fire OS 6 sticks (below API 28) use the `dumpsys gfxinfo` route for all three.

Record the numbers here:

| Device | Build | Journey | Frame duration P50 / P90 / P99 (ms) | Frame overrun P90 / P99 (ms) or janky % | Notes |
|---|---|---|---|---|---|
| Fire TV Stick Lite | main | Home scrolling | | | |
| Fire TV Stick Lite | main | Open detail page | | | |
| Fire TV Stick Lite | main | Play → first frame | | | |
| Chromecast with Google TV HD | main | Home scrolling | | | |
| Chromecast with Google TV HD | main | Open detail page | | | |
| Chromecast with Google TV HD | main | Play → first frame | | | |
