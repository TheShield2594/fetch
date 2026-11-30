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
sleep 20

log="$(adb logcat -d)"
if ! adb shell pidof "$package" >/dev/null; then
  echo "$log" | tail -200
  echo "::error::$package is not running 20 s after launch"
  exit 1
fi
if echo "$log" | grep -E "dlopen failed|UnsatisfiedLinkError|FATAL EXCEPTION" | grep -q .; then
  echo "$log" | grep -E -B5 -A30 "dlopen failed|UnsatisfiedLinkError|FATAL EXCEPTION"
  echo "::error::Native library or crash errors in logcat after launching the release APK"
  exit 1
fi
echo "Release APK started and kept running on $actual_page_size-byte pages."
