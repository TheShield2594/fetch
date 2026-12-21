#!/usr/bin/env bash
# Builds an unsigned Fetch-<version>-tvos.ipa for Sideloadly or ATVLoadly to sign.
# Needs macOS with Xcode, JDK 17 and XcodeGen. Writes to tvos/build/.
set -euo pipefail
cd "$(dirname "$0")"
eval "$(./scripts/version.sh)"
export FETCH_VERSION_NAME FETCH_MARKETING_VERSION FETCH_VERSION_CODE
# FETCH_TOP_SHELF=true adds the Top Shelf extension (topshelf.yml), with FETCH_APP_GROUP's App Group.
export FETCH_TOP_SHELF="${FETCH_TOP_SHELF:-false}" FETCH_APP_GROUP="${FETCH_APP_GROUP:-group.com.fetch.tv}"
# Trakt's client id goes into Info.plist (project.yml); unset, the app has no Trakt.
export TRAKT_CLIENT_ID="${TRAKT_CLIENT_ID:-}" TRAKT_CLIENT_SECRET="${TRAKT_CLIENT_SECRET:-}" SIMKL_CLIENT_ID="${SIMKL_CLIENT_ID:-}" MDBLIST_CLIENT_ID="${MDBLIST_CLIENT_ID:-}" ANILIST_CLIENT_ID="${ANILIST_CLIENT_ID:-}" MAL_CLIENT_ID="${MAL_CLIENT_ID:-}" MAL_REDIRECT_URI="${MAL_REDIRECT_URI:-}" TMDB_API_KEY="${TMDB_API_KEY:-}"
export IMDB_TAPFRAME_API_BASE_URL="${IMDB_TAPFRAME_API_BASE_URL:-}" IMDB_RATINGS_API_BASE_URL="${IMDB_RATINGS_API_BASE_URL:-}"

# FETCH_SKIP_GRADLE=1 uses the framework a build before this one made.
if [ "${FETCH_SKIP_GRADLE:-}" != "1" ]; then
  (cd .. && ./gradlew --no-daemon -Pfetch.desktopOnly=true :tvos-kit:assembleFetchSharedReleaseXCFramework)
fi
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
if [ "$FETCH_TOP_SHELF" = "true" ]; then
  ipa="Fetch-${FETCH_VERSION_NAME}-tvos-topshelf.ipa"
else
  ipa="Fetch-${FETCH_VERSION_NAME}-tvos.ipa"
fi
(cd build && rm -f "$ipa" && zip -qry "$ipa" Payload)
echo "Built tvos/build/$ipa"
