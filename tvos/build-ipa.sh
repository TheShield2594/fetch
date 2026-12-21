#!/usr/bin/env bash
# Builds an unsigned Fetch-<version>-tvos.ipa for Sideloadly or ATVLoadly to sign.
# Needs macOS with Xcode, JDK 17 and XcodeGen. Writes to tvos/build/.
set -euo pipefail
cd "$(dirname "$0")"
eval "$(./scripts/version.sh)"
export FETCH_VERSION_NAME FETCH_MARKETING_VERSION FETCH_VERSION_CODE
# Trakt's client id goes into Info.plist (project.yml); unset, the app has no Trakt.
export TRAKT_CLIENT_ID="${TRAKT_CLIENT_ID:-}" TRAKT_CLIENT_SECRET="${TRAKT_CLIENT_SECRET:-}" SIMKL_CLIENT_ID="${SIMKL_CLIENT_ID:-}" MDBLIST_CLIENT_ID="${MDBLIST_CLIENT_ID:-}" ANILIST_CLIENT_ID="${ANILIST_CLIENT_ID:-}" MAL_CLIENT_ID="${MAL_CLIENT_ID:-}" MAL_REDIRECT_URI="${MAL_REDIRECT_URI:-}" TMDB_API_KEY="${TMDB_API_KEY:-}"
export IMDB_TAPFRAME_API_BASE_URL="${IMDB_TAPFRAME_API_BASE_URL:-}" IMDB_RATINGS_API_BASE_URL="${IMDB_RATINGS_API_BASE_URL:-}"

(cd .. && ./gradlew --no-daemon -Pfetch.desktopOnly=true :tvos-kit:assembleFetchSharedReleaseXCFramework)
# The Android TV app's translations of this app's English (Fetch/Localization, not checked in).
python3 scripts/make_strings.py
xcodegen generate --spec project.yml

rm -rf build/Fetch.xcarchive build/Payload
# The framework is already built; the project's build script would only run Gradle again.
FETCH_SKIP_GRADLE=1 xcodebuild archive \
  -project Fetch.xcodeproj \
  -scheme Fetch \
  -sdk appletvos \
  -configuration Release \
  -archivePath build/Fetch.xcarchive \
  CODE_SIGNING_ALLOWED=NO \
  CODE_SIGNING_REQUIRED=NO \
  CODE_SIGN_IDENTITY=""

mkdir -p build/Payload
cp -R build/Fetch.xcarchive/Products/Applications/Fetch.app build/Payload/
ipa="Fetch-${FETCH_VERSION_NAME}-tvos.ipa"
(cd build && rm -f "$ipa" && zip -qry "$ipa" Payload)
echo "Built tvos/build/$ipa"
