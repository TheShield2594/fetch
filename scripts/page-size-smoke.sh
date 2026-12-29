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
# The whole device log after launch, kept for the workflow's artifact whatever the outcome.
full_log="app/build/reports/page-size-smoke/logcat.txt"
mkdir -p "$(dirname "$full_log")"
# Where Gradle writes the results of the instrumented tests, cleared so they are this run's.
results_dir="app/build/outputs/androidTest-results/connected"
rm -rf "$results_dir"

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

# Gradle also reports success when the emulator dies before the first test: the results then hold
# only a "Test run failed to complete" entry. So the results have to show tests that ran and passed.
summary="$(find "$results_dir" -name 'TEST-*.xml' -exec grep -ho '<testsuites [^>]*>' {} + 2>/dev/null || true)"
total() { echo "$summary" | sed -n "s/.* $1=\"\([0-9]*\)\".*/\1/p" | awk '{ n += $1 } END { print n + 0 }'; }
failed=$(($(total failures) + $(total errors)))
passed=$(($(total tests) - failed - $(total skipped)))
if [ "$failed" -gt 0 ] || [ "$passed" -le 0 ]; then
  find "$results_dir" -name 'TEST-*.xml' -exec grep -hA1 -E '<(failure|error)' {} + 2>/dev/null || true
  echo "::error::Gradle reported success, but the native tests did not all run ($passed passed, $failed failed)"
  exit 1
fi
echo "Native tests: $passed passed."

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
  adb logcat -d | tee "$full_log" | tail -200
  echo "::error::$package did not start (full log: $full_log)"
  exit 1
fi
sleep 20
adb logcat -d > "$full_log" || true

app_log="$(adb logcat -d --pid="$pid")"
errors='dlopen failed|UnsatisfiedLinkError|FATAL EXCEPTION'
if echo "$app_log" | grep -E -q "$errors"; then
  echo "$app_log" | grep -E -B5 -A30 "$errors"
  echo "::error::Native library or crash errors from $package (pid $pid) after launch (full log: $full_log)"
  exit 1
fi
if [ "$(adb shell pidof "$package" | tr -d '\r' || true)" != "$pid" ]; then
  tail -200 "$full_log"
  echo "::error::$package (pid $pid) is not running 20 s after launch (full log: $full_log)"
  exit 1
fi
echo "Release APK started and kept running on $actual_page_size-byte pages."
