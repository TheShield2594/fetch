#!/usr/bin/env bash
# The native smoke run on one emulator (.github/workflows/page-size-smoke.yml, #685).
#
# 1. The native instrumented tests (com.fetch.tv.core.nativelibs): every bundled library loads,
#    the decoder extensions are available, and the bundled IAMF sample plays through libiamf.
# 2. The release APK starts and keeps running: no dlopen failure and no crash in its first
#    seconds.
#
# Usage: scripts/page-size-smoke.sh <expected page size in bytes, e.g. 4096 or 16384>
set -euo pipefail

expected_page_size="${1:?expected page size}"
package=com.fetch.tv
release_apk="app/build/outputs/apk/release/app-x86_64-release.apk"

actual_page_size="$(adb shell getconf PAGE_SIZE | tr -d '\r')"
echo "Device page size: $actual_page_size (expected $expected_page_size)"
if [ "$actual_page_size" != "$expected_page_size" ]; then
  echo "::error::The emulator booted with $actual_page_size-byte pages, not $expected_page_size"
  exit 1
fi

# Bounded like scripts/connected-tests.sh, so a hung emulator fails the step instead of the job.
timeout --kill-after=1m 20m ./gradlew --no-daemon :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.package=com.fetch.tv.core.nativelibs \
  -Pandroid.testInstrumentationRunnerArguments.nativeSmoke=true \
  -Pandroid.testInstrumentationRunnerArguments.expectedPageSize="$expected_page_size"

adb install -r "$release_apk"
adb logcat -c
adb shell monkey -p "$package" -c android.intent.category.LAUNCHER 1 >/dev/null

# The app's process id, taken as soon as it appears, so its own log lines can still be found if
# it dies before the check below. Other apps' crashes on the emulator don't count.
pid=""
for _ in $(seq 1 20); do
  pid="$(adb shell pidof "$package" | tr -d '\r' || true)"
  [ -n "$pid" ] && break
  sleep 0.5
done
if [ -z "$pid" ]; then
  adb logcat -d | tail -200
  echo "::error::$package did not start"
  exit 1
fi
sleep 20

app_log="$(adb logcat -d --pid="$pid")"
errors='dlopen failed|UnsatisfiedLinkError|FATAL EXCEPTION'
if echo "$app_log" | grep -E -q "$errors"; then
  echo "$app_log" | grep -E -B5 -A30 "$errors"
  echo "::error::Native library or crash errors from $package (pid $pid) after launch"
  exit 1
fi
if [ "$(adb shell pidof "$package" | tr -d '\r' || true)" != "$pid" ]; then
  adb logcat -d | tail -200
  echo "::error::$package (pid $pid) is not running 20 s after launch"
  exit 1
fi
echo "Release APK started and kept running on $actual_page_size-byte pages."
