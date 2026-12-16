#!/usr/bin/env bash
# Compiles the Apple TV app's Kotlin on any host, Linux included, to catch what only the macOS
# CI job would otherwise find: a JVM-only call in :shared's commonMain (putIfAbsent, String.format,
# java.*), an appleMain mistake in :shared, or a compile error in the kit (tvos/kit).
#
# It compiles metadata, not binaries: no linking, no tests, no Swift. Those still need a Mac.
#
# The kit's appleMain metadata compile can't see the declarations in :shared's appleMain, which
# sits behind the RE2 cinterop, so FetchKit.kt's uses of AddonClient.create and KtorTransport
# always come out unresolved here. Those exact errors are expected and ignored; any other error
# fails the check.
#
# Usage: tvos/scripts/check-kotlin.sh
set -uo pipefail

cd "$(dirname "$0")/../.."
log="$(mktemp)"
trap 'rm -f "$log"' EXIT

./gradlew -q -Pfetch.desktopOnly=true \
  :shared:compileCommonMainKotlinMetadata \
  :shared:compileAppleMainKotlinMetadata \
  :tvos-kit:compileAppleMainKotlinMetadata >"$log" 2>&1
status=$?

expected="/tvos/kit/src/appleMain/kotlin/com/fetch/tv/kit/FetchKit\.kt:[0-9]+:[0-9]+ Unresolved reference '(create|KtorTransport)'\.$"
errors="$(grep -E '^e: ' "$log" | grep -Ev "$expected")"

if [ -n "$errors" ]; then
  echo "$errors"
  echo "check-kotlin: the Apple Kotlin doesn't compile." >&2
  exit 1
fi
if [ $status -ne 0 ] && ! grep -q ':tvos-kit:compileAppleMainKotlinMetadata' "$log"; then
  # Gradle failed somewhere other than the kit's known errors (a shared task, configuration).
  cat "$log"
  echo "check-kotlin: Gradle failed." >&2
  exit 1
fi
echo "check-kotlin: Apple Kotlin compiles (metadata)."
