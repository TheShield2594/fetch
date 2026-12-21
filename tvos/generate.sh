#!/usr/bin/env bash
# Generates tvos/Fetch.xcodeproj from project.yml, with the version from app/build.gradle.kts.
# Needs XcodeGen (brew install xcodegen). Build FetchShared.xcframework first, once, so Xcode
# finds it when it plans the build:
#   ./gradlew -Pfetch.desktopOnly=true :tvos-kit:assembleFetchSharedReleaseXCFramework
set -euo pipefail
cd "$(dirname "$0")"
eval "$(./scripts/version.sh)"
export FETCH_VERSION_NAME FETCH_MARKETING_VERSION FETCH_VERSION_CODE
# FETCH_TOP_SHELF=true adds the Top Shelf extension (topshelf.yml), with FETCH_APP_GROUP's App Group.
export FETCH_TOP_SHELF="${FETCH_TOP_SHELF:-false}" FETCH_APP_GROUP="${FETCH_APP_GROUP:-group.com.fetch.tv}"
# Trakt's client id goes into Info.plist (project.yml); unset, the app has no Trakt.
export TRAKT_CLIENT_ID="${TRAKT_CLIENT_ID:-}" TRAKT_CLIENT_SECRET="${TRAKT_CLIENT_SECRET:-}" SIMKL_CLIENT_ID="${SIMKL_CLIENT_ID:-}" MDBLIST_CLIENT_ID="${MDBLIST_CLIENT_ID:-}" ANILIST_CLIENT_ID="${ANILIST_CLIENT_ID:-}" MAL_CLIENT_ID="${MAL_CLIENT_ID:-}" MAL_REDIRECT_URI="${MAL_REDIRECT_URI:-}" TMDB_API_KEY="${TMDB_API_KEY:-}"
# The Android TV app's translations of this app's English (Fetch/Localization, not checked in).
python3 scripts/make_strings.py
xcodegen generate --spec project.yml
