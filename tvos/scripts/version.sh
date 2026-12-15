#!/usr/bin/env bash
# Prints the app's version, from app/build.gradle.kts, as shell assignments:
#   FETCH_VERSION_NAME       versionName as is, e.g. 2.0.0-beta.4
#   FETCH_MARKETING_VERSION  the numbers alone (CFBundleShortVersionString), e.g. 2.0.0
#   FETCH_VERSION_CODE       versionCode (CFBundleVersion), e.g. 2004
set -euo pipefail
gradle_file="$(dirname "$0")/../../app/build.gradle.kts"
name=$(sed -nE 's/^[[:space:]]*versionName = "([^"]+)".*/\1/p' "$gradle_file" | head -n1)
code=$(sed -nE 's/^[[:space:]]*versionCode = ([0-9]+).*/\1/p' "$gradle_file" | head -n1)
if [ -z "$name" ] || [ -z "$code" ]; then
  echo "version.sh: versionName or versionCode not found in $gradle_file" >&2
  exit 1
fi
marketing=$(printf '%s' "$name" | sed -E 's/^([0-9]+(\.[0-9]+){0,2}).*/\1/')
echo "FETCH_VERSION_NAME=$name"
echo "FETCH_MARKETING_VERSION=$marketing"
echo "FETCH_VERSION_CODE=$code"
