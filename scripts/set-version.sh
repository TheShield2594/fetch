#!/usr/bin/env bash
# Sets the release version for the TV app, the desktop app and the website at once.
#
#   scripts/set-version.sh 1.9.8            # versionCode worked out from the previous one
#   scripts/set-version.sh 2.0.0 2001       # or given outright
#
# They ship together: one run of the Release workflow builds the APKs, the desktop packages and
# the website's Docker images from one tag, and refuses to start unless app/build.gradle.kts and
# every web package.json carry the same version. The desktop app reads versionName, so it needs
# nothing of its own.
#
# versionCode follows docs/releasing.md (MAJOR × 1000 + MINOR × 100 + N, N counting the builds of
# that minor line): the next build of the same minor line is the previous code + 1, and the first
# build of a new line is MAJOR × 1000 + MINOR × 100 + 1. Pass the code yourself when that doesn't
# apply; the Release workflow refuses one that doesn't go up either way.

set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
gradle_file="$repo_root/app/build.gradle.kts"

version="${1:-}"
explicit_code="${2:-}"
if [[ -z "$version" ]]; then
    echo "Usage: scripts/set-version.sh <major.minor.patch[-pre]> [versionCode]" >&2
    exit 1
fi
if [[ ! "$version" =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-[0-9A-Za-z]+(\.[0-9A-Za-z]+)*)?$ ]]; then
    echo "\"$version\" is not a major.minor.patch version (with an optional -pre suffix)." >&2
    exit 1
fi
major="${BASH_REMATCH[1]}"
minor="${BASH_REMATCH[2]}"

current_name="$(sed -nE 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([^"]+)".*$/\1/p' "$gradle_file" | head -n 1)"
current_code="$(sed -nE 's/^[[:space:]]*versionCode[[:space:]]*=[[:space:]]*([0-9]+).*$/\1/p' "$gradle_file" | head -n 1)"
if [[ -z "$current_name" || -z "$current_code" ]]; then
    echo "Could not read versionName and versionCode from app/build.gradle.kts." >&2
    exit 1
fi

if [[ -n "$explicit_code" ]]; then
    if [[ ! "$explicit_code" =~ ^[1-9][0-9]*$ ]]; then
        echo "\"$explicit_code\" is not a versionCode." >&2
        exit 1
    fi
    new_code="$explicit_code"
elif [[ "$version" == "$current_name" ]]; then
    new_code="$current_code"
else
    line_base=$(( 10#$major * 1000 + 10#$minor * 100 ))
    if (( 10#$current_code > line_base && 10#$current_code < line_base + 100 )); then
        new_code=$(( 10#$current_code + 1 ))
    else
        new_code=$(( line_base + 1 ))
    fi
fi

# A new version needs a higher code; re-running for the version already set may keep the code, but
# never lower it.
if (( 10#$new_code < 10#$current_code )) || { [[ "$version" != "$current_name" ]] && (( 10#$new_code == 10#$current_code )); }; then
    echo "versionCode $new_code doesn't go up from $current_code. Pass one explicitly: scripts/set-version.sh $version <versionCode>" >&2
    exit 1
fi
if (( 10#$minor >= 10 )) && [[ -z "$explicit_code" ]]; then
    echo "Warning: minor version $minor is past the versionCode scheme's 0-9 range, so $new_code can collide with a later major version. Consider passing the code explicitly." >&2
fi

# The web manifests first: that script checks all six before writing any, so a failure here leaves
# the Gradle file untouched too.
node "$repo_root/web/scripts/set-version.mjs" "$version" > /dev/null

sed -i -E \
    -e "s/^([[:space:]]*versionName[[:space:]]*=[[:space:]]*)\"[^\"]+\"/\1\"$version\"/" \
    -e "s/^([[:space:]]*versionCode[[:space:]]*=[[:space:]]*)[0-9]+/\1$new_code/" \
    "$gradle_file"

echo "app/build.gradle.kts → versionName $version, versionCode $new_code (was $current_name, $current_code)"
echo "web/**/package.json  → $version"
echo
echo "Next: close web/CHANGELOG.md's [Unreleased] as [$version], commit, merge to main, then run"
echo "Actions → Release with the tag v$version."
