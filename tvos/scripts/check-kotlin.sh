#!/usr/bin/env bash
# Compiles the Apple TV app's Kotlin on any host, Linux included, to catch what only the macOS
# CI job would otherwise find: a JVM-only call in :shared's commonMain (putIfAbsent, String.format,
# java.*), an appleMain mistake in :shared, or a compile error in the kit (tvos/kit).
#
# It compiles metadata, not binaries: no linking, no tests, no Swift. Those still need a Mac.
#
# The kit's appleMain metadata compile can't see the declarations in :shared's appleMain, which
# sits behind the RE2 cinterop, so FetchKit.kt's uses of AddonClient.create and KtorTransport
# always come out unresolved here (six errors). Exactly those are expected and ignored; any other
# error, or any other count of them, fails the check.
#
# It also checks the names of tests that run on Apple (commonTest, appleTest): Kotlin/Native
# refuses a backticked name with any of , . ; : / < > [ ] \ in it, which the JVM accepts.
#
# Usage: tvos/scripts/check-kotlin.sh
set -uo pipefail

cd "$(dirname "$0")/../.."

bad_names="$(grep -rnE 'fun `[^`]*[],.;:/<>[\\][^`]*`' shared/src/commonTest shared/src/appleTest tvos/kit/src/appleTest 2>/dev/null)"
if [ -n "$bad_names" ]; then
  echo "$bad_names"
  echo "check-kotlin: these test names have characters Kotlin/Native refuses (, . ; : / < > [ ] \\)." >&2
  exit 1
fi
log="$(mktemp)"
trap 'rm -f "$log"' EXIT

./gradlew -q -Pfetch.desktopOnly=true \
  :shared:compileCommonMainKotlinMetadata \
  :shared:compileAppleMainKotlinMetadata \
  :tvos-kit:compileAppleMainKotlinMetadata >"$log" 2>&1
status=$?

expected="/tvos/kit/src/appleMain/kotlin/com/fetch/tv/kit/FetchKit\.kt:[0-9]+:[0-9]+ Unresolved reference '(create|KtorTransport)'\.$"
errors="$(grep -E '^e: ' "$log" | grep -Ev "$expected")"
known="$(grep -E '^e: ' "$log" | grep -cE "$expected")"

if [ -n "$errors" ]; then
  echo "$errors"
  echo "check-kotlin: the Apple Kotlin doesn't compile." >&2
  exit 1
fi
# A failed run passes only when its errors are exactly the known ones: three uses each of
# AddonClient.create and KtorTransport in FetchKit.kt. Anything else (an out-of-memory, a
# shared task failing, a new use of either) fails the check.
if [ $status -ne 0 ] && { [ "$known" -ne 6 ] || ! grep -q "Execution failed for task ':tvos-kit:compileAppleMainKotlinMetadata'" "$log"; }; then
  cat "$log"
  echo "check-kotlin: Gradle failed (expected only the 6 known FetchKit.kt errors, found $known)." >&2
  exit 1
fi
echo "check-kotlin: Apple Kotlin compiles (metadata)."
