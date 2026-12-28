#!/usr/bin/env python3
"""Fetch real YouTube TV (TVHTML5) responses and save them, trimmed, as parser test fixtures.

Signed out, this saves search, a search continuation, a channel page and its tab pages, a
playlist, `next`, and `next` for a video played from that playlist. It also saves the YouTube
Kids home feed (`kids_home`, browsed as the TV kids client with the kids referer and never signed
in) and, when that feed has tabs, one it didn't fill in (`kids_home_tab`). With YT_ACCESS_TOKEN set to a signed-in TV access
token it also saves the home, subscriptions and history feeds.

A failing kids request is printed and skipped; the other fixtures are still written. The script
exits non-zero only if nothing was written.

    scripts/youtube_fixtures.py                        # write to shared/src/jvmTest/resources/youtube
    scripts/youtube_fixtures.py --out /tmp/youtube     # write elsewhere (the scheduled check does)

The trim keeps every key YouTubeResponseParser reads. It drops tracking, logging, styling and
accessibility data, keeps only the widest thumbnail, and shortens long lists to their first
items plus the last one, where YouTube puts the continuation. A Shorts shelf is kept wherever it is:
channels move theirs around, and the parser's checks need it.
"""

import argparse
import json
import os
import sys
import urllib.request

INNERTUBE_URL = "https://www.youtube.com/youtubei/v1"
# Kept in step with YouTubeService.
CLIENT_NAME = "TVHTML5"
CLIENT_NAME_ID = "7"
CLIENT_VERSION = "7.20260901.15.00"
USER_AGENT = (
    "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold (unlike Gecko), "
    "Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)"
)

REFERER = "https://www.youtube.com/tv"
KIDS_REFERER = "https://www.youtube.com/tv/kids"
KIDS_HOME = "FEkids_home"
# The kids feed needs the old TV kids client: sent as TVHTML5, FEkids_home answers 400 "invalid
# argument". Kept in step with YouTubeInnerTube.KIDS_CLIENT_* and SmartTube's TV_KIDS (which sends
# no client-name header for it).
KIDS_CLIENT_NAME = "TVHTML5_KIDS"
KIDS_CLIENT_VERSION = "3.20231113.03.00"

SEARCH_QUERY = "nasa"
CHANNEL_ID = "UCLA_DiR1FfKNvjuUpBHmylQ"  # NASA

DROPPED_KEYS = {
    "trackingParams", "clickTrackingParams", "serializedContextData", "loggingContext",
    "loggingDirectives", "accessibility", "accessibilityData", "accessibilityText", "effects",
    "focusAppearance", "hoverAppearance", "darkColorPalette", "lightColorPalette",
    "watchEndpointSupportedOnesieConfig", "playerParams", "ustreamerConfig",
    "vssLoggingContext", "qoeLoggingContext", "sequenceParams", "styling", "metadataStyling",
    "responseContext", "frameworkUpdates", "adSignalsInfo", "topbar", "microformat",
    "attestation", "playerOverlays", "engagementPanels", "onResponseReceivedEndpoints",
    "transcriptRenderer", "reelPlayerOverlayRenderer", "commonConfig",
}
LIST_HEAD = 5
SHORTS_SHELF = "TVHTML5_SHELF_RENDERER_TYPE_SHORTS"


def innertube(endpoint, params, token=None, kids=False):
    client_name = KIDS_CLIENT_NAME if kids else CLIENT_NAME
    client_version = KIDS_CLIENT_VERSION if kids else CLIENT_VERSION
    body = {
        "context": {
            "client": {
                "clientName": client_name,
                "clientVersion": client_version,
                "clientScreen": "WATCH",
                "userAgent": USER_AGENT,
                "tvAppInfo": {"appQuality": "TV_APP_QUALITY_FULL_ANIMATION", "zylonLeftNav": True},
                "webpSupport": False,
                "animatedWebpSupport": True,
                "hl": "en",
                "gl": "US",
                "utcOffsetMinutes": 0,
            },
            "user": {"enableSafetyMode": kids, "lockedSafetyMode": False},
        },
        "racyCheckOk": True,
        "contentCheckOk": True,
        **params,
    }
    headers = {
        "Content-Type": "application/json",
        "User-Agent": USER_AGENT,
        "Origin": "https://www.youtube.com",
        "Referer": KIDS_REFERER if kids else REFERER,
    }
    if not kids:
        headers["X-YouTube-Client-Name"] = CLIENT_NAME_ID
        headers["X-YouTube-Client-Version"] = CLIENT_VERSION
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(
        f"{INNERTUBE_URL}/{endpoint}?prettyPrint=false",
        data=json.dumps(body).encode(),
        headers=headers,
    )
    with urllib.request.urlopen(request, timeout=30) as response:
        return json.load(response)


def is_shorts_shelf(item):
    shelf = item.get("shelfRenderer") if isinstance(item, dict) else None
    return isinstance(shelf, dict) and shelf.get("tvhtml5ShelfRendererType") == SHORTS_SHELF


def trim(value):
    if isinstance(value, dict):
        out = {}
        for key, child in value.items():
            if key in DROPPED_KEYS:
                continue
            if key in ("thumbnails", "sources") and isinstance(child, list) and child:
                # The parser only ever picks the widest.
                child = [max(child, key=lambda t: t.get("width", 0) if isinstance(t, dict) else 0)]
            out[key] = trim(child)
        return out
    if isinstance(value, list):
        if len(value) > LIST_HEAD + 1:
            value = value[:LIST_HEAD] + [v for v in value[LIST_HEAD:-1] if is_shorts_shelf(v)] + value[-1:]
        return [trim(child) for child in value]
    return value


def find_all(value, key):
    """Every value under [key] anywhere in [value], in document order."""
    if isinstance(value, dict):
        for k, child in value.items():
            if k == key:
                yield child
            yield from find_all(child, key)
    elif isinstance(value, list):
        for child in value:
            yield from find_all(child, key)


def first_continuation(response):
    for item in find_all(response, "continuationItemRenderer"):
        endpoint = item.get("continuationEndpoint", {})
        token = endpoint.get("continuationCommand", {}).get("token")
        if token:
            return token
        for command in endpoint.get("commandExecutorCommand", {}).get("commands", []):
            token = command.get("continuationCommand", {}).get("token")
            if token:
                return token
    for data in find_all(response, "nextContinuationData"):
        if data.get("continuation"):
            return data["continuation"]
    return None


def channel_tabs(response):
    """The channel's tab links (title, browse id, params): the untitled row of channel tiles."""
    tabs = []
    for tile in find_all(response, "tileRenderer"):
        if tile.get("contentType") != "TILE_CONTENT_TYPE_CHANNEL":
            continue
        endpoint = tile.get("onSelectCommand", {}).get("browseEndpoint", {})
        if endpoint.get("browseId") != CHANNEL_ID or not endpoint.get("params"):
            continue
        titles = [t for m in find_all(tile, "tileMetadataRenderer") for t in [m.get("title", {})]]
        title = next((t.get("simpleText") or "".join(r.get("text", "") for r in t.get("runs", [])) for t in titles), "")
        tabs.append((title or f"tab{len(tabs)}", endpoint["browseId"], endpoint["params"]))
    return tabs


def kids_tab_params(response):
    """The `params` of a kids home tab the feed didn't fill in (it fills only the one it opens on),
    so the tab fixture holds different videos; the first tab's when all are filled. None with no tabs."""
    found = []
    for anchor in find_all(response, "anchoredSectionRenderer"):
        endpoint = anchor.get("navigationEndpoint", {}).get("browseEndpoint", {})
        if endpoint.get("browseId") == KIDS_HOME and endpoint.get("params"):
            found.append((anchor.get("content") is None, endpoint["params"]))
    empty = [params for unfilled, params in found if unfilled]
    return (empty or [params for _, params in found] or [None])[0]


def fetch_kids(out):
    """Adds the YouTube Kids home feed and one of its other tabs to [out]. Always signed out: no token is
    passed, so no Authorization header is sent even when YT_ACCESS_TOKEN is set."""
    try:
        kids_home = innertube("browse", {"browseId": KIDS_HOME}, kids=True)
    except Exception as e:  # noqa: BLE001 - a kids failure must not lose the other fixtures
        print(f"kids_home: failed: {e}", file=sys.stderr)
        return
    out["kids_home"] = kids_home
    params = kids_tab_params(kids_home)
    if not params:
        print("kids_home: no tabs, skipping kids_home_tab", file=sys.stderr)
        return
    try:
        out["kids_home_tab"] = innertube("browse", {"browseId": KIDS_HOME, "params": params}, kids=True)
    except Exception as e:  # noqa: BLE001
        print(f"kids_home_tab: failed: {e}", file=sys.stderr)


def first_playlist(response):
    for endpoint in find_all(response, "browseEndpoint"):
        browse_id = endpoint.get("browseId", "")
        if browse_id.startswith("VLPL"):
            return browse_id
    return None


def first_video(response):
    for endpoint in find_all(response, "watchEndpoint"):
        if endpoint.get("videoId"):
            return endpoint["videoId"]
    return None


def fetch_all(token=None):
    """name -> response. Names are the fixture file names, without .json."""
    out = {}
    search = innertube("search", {"query": SEARCH_QUERY})
    out["search"] = search
    continuation = first_continuation(search)
    if continuation:
        out["search_continuation"] = innertube("search", {"continuation": continuation})
    channel = innertube("browse", {"browseId": CHANNEL_ID})
    out["channel"] = channel
    for title, browse_id, params in channel_tabs(channel):
        name = "".join(c for c in title.lower() if c.isalnum())
        out[f"channel_tab_{name}"] = innertube("browse", {"browseId": browse_id, "params": params})
    playlist_id = first_playlist(channel)
    if playlist_id:
        playlist = innertube("browse", {"browseId": playlist_id})
        out["playlist"] = playlist
        playlist_video = first_video(playlist)
        if playlist_video:
            # Played from the playlist: Up Next is the playlist's next video.
            out["next_playlist"] = innertube("next", {"videoId": playlist_video, "playlistId": playlist_id[2:]})
    video_id = first_video(channel) or first_video(search)
    if video_id:
        out["next"] = innertube("next", {"videoId": video_id})
    fetch_kids(out)
    if token:
        out["home"] = innertube("browse", {"browseId": "default"}, token)
        out["subscriptions"] = innertube("browse", {"browseId": "FEsubscriptions"}, token)
        out["history"] = innertube("browse", {"browseId": "FEhistory"}, token)
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    parser.add_argument("--out", default=os.path.join(root, "shared/src/jvmTest/resources/youtube"))
    args = parser.parse_args()
    os.makedirs(args.out, exist_ok=True)
    responses = fetch_all(os.environ.get("YT_ACCESS_TOKEN"))
    for name, response in responses.items():
        path = os.path.join(args.out, f"{name}.json")
        with open(path, "w", encoding="utf-8") as f:
            json.dump(trim(response), f, ensure_ascii=False, indent=1)
            f.write("\n")
        print(f"{path}: {os.path.getsize(path)} bytes")
    return 0 if responses else 1


if __name__ == "__main__":
    sys.exit(main())
