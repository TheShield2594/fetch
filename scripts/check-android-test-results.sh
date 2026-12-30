#!/usr/bin/env bash
# Checks that instrumented tests really ran after Gradle reported success.
#
# Gradle also reports success when the emulator dies before the first test: the results then hold
# only a "testRunFailed" entry ("Test run failed to complete"). So the results have to show tests
# that ran and passed.
#
# Usage: scripts/check-android-test-results.sh <results directory>...
# Exit code: 0 when tests ran and none failed, 1 when a test failed, 2 when no test ran or the
# run was cut short.
set -uo pipefail

results() { find "$@" -name 'TEST-*.xml' -exec cat {} + 2>/dev/null; }
xml="$(results "$@")"
summary="$(grep -o '<testsuites [^>]*>' <<< "$xml")"
total() { sed -n "s/.* $1=\"\([0-9]*\)\".*/\1/p" <<< "$summary" | awk '{ n += $1 } END { print n + 0 }'; }

failed=$(($(total failures) + $(total errors)))
passed=$(($(total tests) - failed - $(total skipped)))
cut_short=$(grep -c '<testcase name="testRunFailed"' <<< "$xml")

if [ "$failed" -eq 0 ] && [ "$passed" -gt 0 ]; then
  echo "Instrumented tests: $passed passed."
  exit 0
fi
grep -A1 -E '<(failure|error)[ >]' <<< "$xml"
if [ "$failed" -gt "$cut_short" ]; then
  echo "::error::Instrumented tests failed ($passed passed, $failed failed)."
  exit 1
fi
echo "Gradle reported success, but the instrumented tests did not all run ($passed passed)."
exit 2
