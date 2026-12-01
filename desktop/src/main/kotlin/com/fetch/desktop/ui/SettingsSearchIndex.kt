package com.fetch.desktop.ui

import com.fetch.desktop.SettingsPage
import com.fetch.desktop.i18n.tr
import com.fetch.desktop.SettingsPage.ABOUT
import com.fetch.desktop.SettingsPage.ACCOUNT
import com.fetch.desktop.SettingsPage.ADDONS
import com.fetch.desktop.SettingsPage.ADVANCED
import com.fetch.desktop.SettingsPage.APPEARANCE
import com.fetch.desktop.SettingsPage.AUDIO
import com.fetch.desktop.SettingsPage.COLLECTIONS
import com.fetch.desktop.SettingsPage.CONTENT_DISCOVERY
import com.fetch.desktop.SettingsPage.FILTER_ROWS
import com.fetch.desktop.SettingsPage.HOME_CATALOGS
import com.fetch.desktop.SettingsPage.LAYOUT
import com.fetch.desktop.SettingsPage.MDBLIST
import com.fetch.desktop.SettingsPage.MEDIA_SERVERS
import com.fetch.desktop.SettingsPage.PLAYBACK_BASICS
import com.fetch.desktop.SettingsPage.PLAYER
import com.fetch.desktop.SettingsPage.PROFILES
import com.fetch.desktop.SettingsPage.SKIP_SEGMENTS
import com.fetch.desktop.SettingsPage.STREAM_BADGES
import com.fetch.desktop.SettingsPage.STREAM_SELECTION
import com.fetch.desktop.SettingsPage.SUBTITLES
import com.fetch.desktop.SettingsPage.TMDB
import com.fetch.desktop.SettingsPage.TRACKING
import com.fetch.desktop.SettingsPage.UP_NEXT
import com.fetch.desktop.SettingsPage.YOUTUBE
import com.fetch.desktop.TrackingService
import com.fetch.desktop.data.ExperiencePolicy
import com.fetch.desktop.skip.SegmentType
import com.fetch.desktop.youtube.label
import com.fetch.tv.data.youtube.SponsorBlockCategory
import com.fetch.tv.domain.model.ExperienceMode

/**
 * One setting search can find: the row's [title] as its page shows it (so the row can be
 * highlighted), the [page] it's on and words people might type instead. [essential] marks the
 * rows Essential mode keeps on the pages it shows only in part ([ExperiencePolicy.reducedPages]).
 * [opens] is the sub-page a hub row leads to (Content & Discovery's rows); the entry is left out
 * wherever that page is hidden, as its row is.
 */
data class SettingsSearchEntry(
    val title: String,
    val page: SettingsPage,
    val keywords: List<String> = emptyList(),
    val section: String? = null,
    val essential: Boolean = false,
    val opens: SettingsPage? = null
)

private fun e(
    title: String,
    page: SettingsPage,
    vararg keywords: String,
    section: String? = null,
    essential: Boolean = false,
    opens: SettingsPage? = null
) = SettingsSearchEntry(title, page, keywords.toList(), section, essential, opens)

/**
 * Every desktop setting by page, as the TV's `settingsSearchIndex`. A title is a row's title, a
 * section's title or a page's header, as its page shows it: each of these lights up when search
 * opens it. Rows built from a list (the automatic skips, Trakt and Simkl, SponsorBlock's kinds)
 * are built from the same list here. SettingsSearchIndexTest checks every page has entries and
 * every title is one a row, section or header really shows, so a renamed row can't linger here.
 */
val settingsSearchIndex: List<SettingsSearchEntry> = listOf(
    // People
    e(
        "Profiles", PROFILES, "users", "people", "pin", "kids", "limits", "screen time", "bedtime", "maturity rating",
        "parental", "unrated", "autoplay in a row", "switch profile"
    ),
    e("Remember Last Profile", PROFILES, "start-up", "profile picker", "who's watching", section = "At Start-up"),
    e("Lock profiles without limits", PROFILES, "pin", "lock", "parental", "limits", section = "Locks"),

    // Playback › Player
    e("Default Player", PLAYER, "mpv", "built-in", "external", "ask every time", "libmpv"),
    e("Draw with the graphics card", PLAYER, "gpu", "opengl", "software", "hdr"),
    e("Start in fullscreen", PLAYER, "full screen", "window"),
    e("Hardware Decoding", PLAYER, "hwdec", "gpu", "vaapi", "decoder"),
    e("Picture", PLAYER, "aspect", "zoom", "crop", "stretch", "fit"),
    e("Match frame rate", PLAYER, "refresh rate", "judder", "24p", "video sync", "display-resample"),
    e("Pause overlay", PLAYER, "paused", "synopsis", section = "Player interface"),
    e("Content warnings", PLAYER, "parents guide", "parental guide", "rating", "violence", section = "Player interface"),
    e("Cache size", PLAYER, "buffer", "memory", "read ahead", section = "Buffer"),
    e("Extra mpv options", PLAYER, "arguments", "flags", "command line", section = "Advanced"),
    e("Playback stats overlay", PLAYER, "stats", "hud", "cpu", "bitrate", "stream info", section = "Advanced"),

    // Playback › Stream Selection
    e("Play", STREAM_SELECTION, "autoplay", "best match", "first source", "pattern", "manual", "pick every time", section = "When you press Play"),
    e("Pattern", STREAM_SELECTION, "regex", "regular expression", section = "When you press Play"),
    e("Stream selection timeout", STREAM_SELECTION, "addon timeout", "wait", "slow addons", "seconds", "instant", "unlimited", section = "When you press Play"),
    e("Start without waiting for every addon", STREAM_SELECTION, "start early", "faster", "best match", section = "When you press Play"),
    e("Limit autoplay to chosen addons", STREAM_SELECTION, "allowed addons", "autoplay addons", section = "When you press Play"),
    e("Allowed addons for autoplay", STREAM_SELECTION, "chosen addons", "autoplay addons", section = "When you press Play"),
    e("Reuse last link", STREAM_SELECTION, "last link", "cache", "same link", section = "When you press Play"),
    e("Last link cache duration", STREAM_SELECTION, "reuse last link", "hours", "cache", section = "When you press Play"),
    e("Show the pick on the Play button", STREAM_SELECTION, "best match preview", "play button", "prefetch", section = "When you press Play"),
    e("Try the next source when one fails", STREAM_SELECTION, "fallback", "next source", "failed", section = "When you press Play"),
    e("Stream badges", STREAM_SELECTION, "fusion", "labels", "images"),
    e("Preferred quality", STREAM_SELECTION, "resolution", "4k", "1080p", "2160p", section = "Quality"),
    e("Maximum quality", STREAM_SELECTION, "resolution", "limit", section = "Quality"),
    e("Preferred video codec", STREAM_SELECTION, "hevc", "av1", "h264", "x265", section = "Quality"),
    e("Preferred file size", STREAM_SELECTION, "gb", "size", section = "File size"),
    e("Maximum file size", STREAM_SELECTION, "gb", "size", section = "File size"),
    e("Minimum file size", STREAM_SELECTION, "gb", "size", section = "File size"),
    e("Preferred audio languages", STREAM_SELECTION, "dub", "language", section = "Languages"),
    e("Skip audio languages", STREAM_SELECTION, "exclude", "language", section = "Languages"),
    e("Skip release types", STREAM_SELECTION, "cam", "web", "bluray", "remux", section = "Skip"),
    e("Skip audio formats", STREAM_SELECTION, "atmos", "dts", "truehd", section = "Skip"),
    e("Never auto-play CAM or telesync", STREAM_SELECTION, "cam", "ts", section = "Skip"),
    e("Skip Dolby Vision profile 5", STREAM_SELECTION, "dv", "hdr", "purple", "green", section = "Skip"),
    e("Preferred addons", STREAM_SELECTION, "addon", "provider", section = "Addons"),
    e("Preferred release groups", STREAM_SELECTION, "group", "release", section = "Release groups"),
    e("Skip release groups", STREAM_SELECTION, "group", "release", "exclude", section = "Release groups"),
    e("Prefer my own library", STREAM_SELECTION, "jellyfin", "emby", "plex", "media server", section = "Results"),
    e("Prefer cached debrid results", STREAM_SELECTION, "real-debrid", "premiumize", "torbox", "cached", section = "Results"),
    e("Results to keep", STREAM_SELECTION, "limit", "max results", section = "Results"),
    e("Results per resolution", STREAM_SELECTION, "limit", section = "Results"),
    e("Size badges", STREAM_BADGES, "fusion", section = "Fusion Style"),
    e("Badge position", STREAM_BADGES, "fusion", section = "Fusion Style"),
    e("Addon logo", STREAM_BADGES, "fusion", section = "Fusion Style"),
    e("Fusion badge URLs", STREAM_BADGES, "import", "badges"),

    // Playback › Up Next
    e("Autoplay next episode", UP_NEXT, "binge", "next episode", "auto play"),
    e("Are you still watching?", UP_NEXT, "still watching", "idle", "sleep"),
    e("Ask after", UP_NEXT, "episodes", "still watching"),
    e("Threshold mode", UP_NEXT, "next episode card", "credits", "percentage", "minutes", section = "Next episode threshold"),
    e("Threshold percentage", UP_NEXT, "next episode card", "percent", section = "Next episode threshold"),
    e("Threshold minutes", UP_NEXT, "next episode card", "before the end", section = "Next episode threshold"),
    e("Preload next episode sources", UP_NEXT, "preload", "next episode", "background", section = "Next episode threshold"),
    e("Prefer binge group (next episode)", UP_NEXT, "binge group", "same source", section = "Binge group"),
    e("Reuse binge group", UP_NEXT, "binge group", "remember", section = "Binge group"),
    e("Fallback when binge group fails", UP_NEXT, "binge group", "fallback", section = "Binge group"),
    e("Post-play recommendations", UP_NEXT, "recommendation", "after a movie", "more like this", section = "After a movie"),
    e("Movie recommendation timing", UP_NEXT, "recommendation", "credits", "percent", section = "After a movie"),

    // Playback › Audio
    e("Preferred Audio Language", AUDIO, "dub", "language", "track"),
    e("Secondary Audio Language", AUDIO, "fallback", "language"),
    e("Audio passthrough", AUDIO, "receiver", "dolby", "dts", "truehd", "spdif", "hdmi"),
    e("Channels", AUDIO, "downmix", "stereo", "5.1", "7.1", "surround", section = "Mixing"),
    e("Normalize downmix", AUDIO, "volume", "dialogue", "loudness", section = "Mixing"),
    e("Volume boost", AUDIO, "louder", "db", "quiet", "amplify", section = "Mixing"),
    e("Skip Silence", AUDIO, "silence", "silent", "speed up", section = "Playback"),
    e("Remember audio delay per device", AUDIO, "audio delay", "sync", "lip sync", "output", section = "Playback"),
    e("Dialogue boost", AUDIO, "centre channel", "center channel", "voices", "speech", section = "Playback"),

    // Playback › Subtitles
    e("Subtitle language", SUBTITLES, "captions", "language", section = "Languages"),
    e("Secondary subtitle language", SUBTITLES, "captions", "fallback", section = "Languages"),
    e("Show subtitles", SUBTITLES, "captions", "off", "foreign", section = "Languages"),
    e("Forward subtitles to external player", SUBTITLES, "opensubtitles", "addon subtitles", section = "Languages"),
    e("Use forced subtitles", SUBTITLES, "forced", "signs", section = "Languages"),
    e("Remove hearing-impaired text", SUBTITLES, "sdh", "cc", "deaf", section = "Languages"),
    e("Size", SUBTITLES, "subtitle size", "font size", "bigger", "smaller", section = "Style"),
    e("Bold", SUBTITLES, "subtitle bold", "weight", section = "Style"),
    e("Text color", SUBTITLES, "subtitle color", "yellow", section = "Style"),
    e("Background box", SUBTITLES, "subtitle background", "box", section = "Style"),
    e("Outline", SUBTITLES, "subtitle outline", "border", "shadow", section = "Style"),
    e("Outline color", SUBTITLES, "subtitle outline", section = "Style"),
    e("Outline width", SUBTITLES, "subtitle outline", "border size", section = "Style"),
    e("Vertical position", SUBTITLES, "subtitle position", "offset", "move up", section = "Style"),
    e("Styled subtitles (ASS/SSA)", SUBTITLES, "ass", "ssa", "anime", "fansub", "override", section = "Style"),
    e("Show Only Preferred Languages", SUBTITLES, "subtitle list", "hide languages", section = "Subtitle list"),
    e("Organise subtitles", SUBTITLES, "organize", "subtitle list", "group", "sort", section = "Subtitle list"),
    e("Separate HDR / Dolby Vision style", SUBTITLES, "hdr subtitles", "dolby vision", "dimmer", section = "HDR"),
    e("HDR Text Color", SUBTITLES, "hdr subtitles", "colour", section = "HDR"),
    e("HDR Subtitle Brightness", SUBTITLES, "hdr subtitles", "dim", "brightness", section = "HDR"),
    e("Auto Sync Subtitles", SUBTITLES, "sync", "timing", "out of sync", "offset", section = "Auto Sync"),
    e("Auto Sync Tolerance", SUBTITLES, "sync", "ms", section = "Auto Sync"),
    e("Thorough Auto Sync Search", SUBTITLES, "sync", "closer match", section = "Auto Sync"),

    // Playback › Skip Segments (the automatic skips follow, from SegmentType.autoSkippable)
    e("AniSkip", SKIP_SEGMENTS, "anime", "openings", "endings", "aniskip.com", section = "Anime"),
    e("Enable Anime Skip", SKIP_SEGMENTS, "anime", "anime-skip.com", "timestamps", section = "Anime"),
    e("Client ID", SKIP_SEGMENTS, "anime skip", "anime-skip.com", "key", section = "Anime"),
    e("Show Skip button", SKIP_SEGMENTS, "skip intro", "button", section = "Skip button"),
    e("IntroDB server", SKIP_SEGMENTS, "introdb", "self-hosted", section = "Advanced"),
    e("IntroDB API key", SKIP_SEGMENTS, "introdb", "mark", "submit", "markers", section = "Advanced"),

    // Playback basics (Essential)
    e("Default Player", PLAYBACK_BASICS, "mpv", "built-in", "ask every time", section = "Playback basics"),
    e("Stream selection", PLAYBACK_BASICS, "autoplay", "manual", "best match", "first source", section = "Playback basics"),
    e("Auto-play next episode", PLAYBACK_BASICS, "binge", "next episode", section = "Playback basics"),
    e("Subtitle language", PLAYBACK_BASICS, "captions", section = "Subtitles and audio"),
    e("Use forced subtitles", PLAYBACK_BASICS, "forced", "signs", section = "Subtitles and audio"),
    e("Subtitle size", PLAYBACK_BASICS, "captions", "bigger", "smaller", section = "Subtitles and audio"),
    e("Audio language", PLAYBACK_BASICS, "dub", "track", section = "Subtitles and audio"),

    // Sources
    e("Addons", CONTENT_DISCOVERY, "stremio", "install", "manifest", "plugins", opens = ADDONS),
    e("Media servers", CONTENT_DISCOVERY, "jellyfin", "emby", "plex", opens = MEDIA_SERVERS),
    e("Home catalogs", CONTENT_DISCOVERY, "rows", "pin", "hide", "order", opens = HOME_CATALOGS),
    e("Home folders", CONTENT_DISCOVERY, "collections", "folders", "rows", opens = COLLECTIONS),
    e("Filter rows", CONTENT_DISCOVERY, "genre", "library rows", opens = FILTER_ROWS),
    e("Addons", ADDONS, "install", "addon", "manifest", "url", "link", "debrid", "stremio"),
    e("Media servers", MEDIA_SERVERS, "add jellyfin", "add emby", "add plex", "jellyfin", "emby", "plex", "server", "sign in"),
    e("Libraries", MEDIA_SERVERS, "jellyfin", "emby", "plex", "refresh libraries", "remove server"),
    e("Media server quality", MEDIA_SERVERS, "transcode", "bitrate", "mbps", section = "Playback"),
    e("Home catalogs", HOME_CATALOGS, "pin to top", "disable", "rows", "rename", "move"),
    e("Follow addons order", HOME_CATALOGS, "manifest order", "catalog order", "rows"),
    e("Home folders", COLLECTIONS, "collections", "import", "export", "json", "folders"),
    e("Filter rows", FILTER_ROWS, "genre", "years", "watched", "rating"),
    e("Status", TMDB, "tmdb key", "api"),
    e("Your TMDB key", TMDB, "api key", "token", "themoviedb", essential = true),
    e("Use TMDB", TMDB, "enrichment", "themoviedb", "metadata", "artwork", section = "Enrichment", essential = true),
    e("Language", TMDB, "tmdb language", "translation", section = "Enrichment"),
    e("Enable on Home", TMDB, "modern home", "hero", "tmdb", section = "Enrichment"),
    e("Enrich Continue Watching", TMDB, "continue watching", "tmdb", section = "Enrichment"),
    e("Artwork", TMDB, "backdrops", "logos", section = "What TMDB fills in"),
    e("Title, description and genres", TMDB, "basic info", "rating", section = "What TMDB fills in"),
    e("Details", TMDB, "runtime", "status", "country", section = "What TMDB fills in"),
    e("Cast and crew", TMDB, "credits", "actors", "people", section = "What TMDB fills in"),
    e("Production companies", TMDB, "studios", section = "What TMDB fills in"),
    e("Networks", TMDB, "channels", section = "What TMDB fills in"),
    e("Episodes", TMDB, "episode names", "stills", section = "What TMDB fills in"),
    e("Trailers", TMDB, "videos", section = "What TMDB fills in"),
    e("More like this", TMDB, "recommendations", "because you watched", section = "What TMDB fills in"),
    e("Collections", TMDB, "trilogy", "series of films", section = "What TMDB fills in"),
    e("Enable MDBList ratings", MDBLIST, "ratings", "imdb", "rotten tomatoes", "metacritic", "letterboxd", section = "Ratings", essential = true),
    e("API key", MDBLIST, "mdblist key", section = "Ratings", essential = true),
    e("Use ratings on Home's hero", MDBLIST, "hero", "home", section = "Ratings"),
    e("Which ratings, in order", MDBLIST, "order", "providers", "rotten tomatoes", "imdb"),
    e("MDBList", MDBLIST, "account", "connect", "watchlist", "lists", section = "Account"),
    e("Sync lists now", MDBLIST, "refresh", "lists", "watchlist", section = "Account"),
    e("Connect with an API key", MDBLIST, "account", section = "Account"),
    e("Which lists to show", MDBLIST, "library lists", section = "Library lists"),

    // Home › Appearance
    e("Color Theme", APPEARANCE, "accent", "colour", "theme", "red", "blue", "custom", essential = true),
    e("Custom", APPEARANCE, "custom theme", "own color", "hex", "gradient", essential = true),
    e("Increase contrast", APPEARANCE, "high contrast", "accessibility", "brighter text", essential = true),
    e("AMOLED Mode", APPEARANCE, "pure black", "oled", "dark"),
    e("Pure Black Surfaces", APPEARANCE, "amoled", "oled", "cards", "black"),
    e("App Font", APPEARANCE, "font", "typeface", "inter", "dm sans", "open sans", section = "Font and Language"),
    e("App Language", APPEARANCE, "language", "locale", "translation", "system default", "english", section = "Font and Language", essential = true),
    e("Ambient Mode", APPEARANCE, "screensaver", "idle", "artwork", "clock", section = "Ambient Mode", essential = true),
    e("Start After", APPEARANCE, "ambient", "idle", "minutes", section = "Ambient Mode", essential = true),
    e("Show", APPEARANCE, "ambient", "artwork", "clock", section = "Ambient Mode", essential = true),
    e("Catalogs", APPEARANCE, "ambient", "rows", section = "Ambient Mode", essential = true),

    // Home › Layout
    e("Show Catalog Type", LAYOUT, "movies", "series", "row titles", section = "Home"),
    e("Show Addon Name", LAYOUT, "row titles", section = "Home"),
    e("Hide unreleased content", LAYOUT, "upcoming", "not out", section = "Home", essential = true),
    e("Show Continue Watching", LAYOUT, "resume", "continue watching", section = "Continue Watching", essential = true),
    e("Show Unaired Next Up Episodes", LAYOUT, "upcoming", "next up", section = "Continue Watching"),
    e("Up Next From Furthest Episode", LAYOUT, "rewatch", "next up", section = "Continue Watching"),
    e("Sort Order", LAYOUT, "continue watching", "upcoming row", "streaming style", section = "Continue Watching", essential = true),
    e("Card Style", LAYOUT, "continue watching", "wide", "poster", "card", section = "Continue Watching"),
    e("Use Episode Thumbnails in Continue Watching", LAYOUT, "thumbnails", "backdrop", section = "Continue Watching"),
    e("Blur Unwatched in Continue Watching", LAYOUT, "spoilers", "blur", section = "Continue Watching"),
    e("Check what's ready in the background", LAYOUT, "ready tonight", "instant", "background", section = "Continue Watching"),
    e("Show Hero", LAYOUT, "hero", "banner", "featured", section = "Hero"),
    e("Fullscreen Hero Backdrop", LAYOUT, "hero", "backdrop", "full screen", section = "Hero"),
    e("Hero Catalogs", LAYOUT, "hero", "rows", section = "Hero"),
    e("Overall Ratings", LAYOUT, "ratings", "imdb", "tmdb", section = "Hero"),
    e("Show full release date", LAYOUT, "release date", "year", section = "Hero"),
    e("Show Poster Labels", LAYOUT, "title", "year", "posters", section = "Poster Card"),
    e("Landscape Poster Mode", LAYOUT, "landscape", "wide cards", section = "Poster Card"),
    e("Always Backdrop with Logo for Landscape Posters", LAYOUT, "landscape", "clearlogo", "logo", section = "Poster Card"),
    e("Card Width", LAYOUT, "poster size", "width", section = "Poster Card"),
    e("Card Height", LAYOUT, "poster size", "height", section = "Poster Card"),
    e("Corner Radius", LAYOUT, "rounded", "corners", section = "Poster Card"),
    e("Expand Focused Poster to Backdrop", LAYOUT, "focused poster", "hover", "expand", section = "Focused Poster"),
    e("Backdrop Expand Delay", LAYOUT, "focused poster", "delay", "seconds", section = "Focused Poster"),
    e("Auto-play Trailers", LAYOUT, "trailer", "autoplay", "title page", section = "Trailers"),
    e("Focused Poster Trailer", LAYOUT, "trailer", "hover", "focused poster", section = "Trailers"),
    e("Trailer Location", LAYOUT, "trailer", "hero", "expanded card", section = "Trailers"),
    e("Play Trailer Muted", LAYOUT, "trailer", "mute", "sound", section = "Trailers"),
    e("Crop trailers to fill", LAYOUT, "trailer", "crop", "black bars", section = "Trailers"),
    e("Trailer Delay", LAYOUT, "trailer", "delay", "seconds", section = "Trailers"),
    e("4K Trailers", LAYOUT, "trailer", "2160p", "uhd", "quality", section = "Trailers"),
    e("Episode Options Overlay", LAYOUT, "episode", "blur", "artwork", "sources", section = "Detail Page"),
    e("Shuffle", LAYOUT, "random episode", "shuffle", section = "Detail Page"),
    e("Blur Unwatched Episodes", LAYOUT, "spoilers", "blur", "thumbnails", section = "Detail Page"),
    e("Episode Ratings", LAYOUT, "ratings", "imdb", "episodes", section = "Detail Page"),
    e("Show Trailer Button", LAYOUT, "trailer", "button", "detail page", section = "Detail Page"),
    e("Prefer meta from external addon", LAYOUT, "metadata", "addon", "meta", section = "Detail Page"),
    e("URL Pattern", LAYOUT, "custom poster", "rpdb", "poster url", section = "Custom Poster Source"),
    e("Placeholders", LAYOUT, "custom poster", "imdb_id", "tmdb_id", section = "Custom Poster Source"),
    e("Apply to", LAYOUT, "custom poster", "screens", section = "Custom Poster Source"),
    e("Discover Location", LAYOUT, "discover", "sidebar", "side panel", "search", section = "Navigation", essential = true),

    // Accounts (Trakt and Simkl follow, from TrackingService)
    e("Account", ACCOUNT, "sync", "fetch website", "pair", "sign in", "self-hosted"),
    e("Fetch website", ACCOUNT, "sync now", "sign out", "pair", "code", "qr", "server address"),
    e("Sync now", TRACKING, "tracking", "refresh", section = "Sync"),
    e("Library source", TRACKING, "library", "trakt", "simkl", "watchlist", section = "Library & Continue Watching"),
    e("Watch progress source", TRACKING, "progress", "continue watching", "resume", section = "Library & Continue Watching"),
    e("Continue Watching window", TRACKING, "days", "continue watching", "how long", section = "Library & Continue Watching"),
    e("More like this", TRACKING, "recommendations", "trakt", "title page", section = "Title pages"),
    e("Show comments", TRACKING, "comments", "trakt", "reviews", section = "Title pages"),
    e("Simkl anime id", TRACKING, "anime", "simkl", "mal", "anilist", section = "Title pages"),
    e("YouTube account", YOUTUBE, "youtube", "google", "switch channel", "channel", "brand account", section = "Account"),
    e("Sign in to YouTube", YOUTUBE, "youtube", "google", "account", section = "Account"),
    e("Sign out of YouTube", YOUTUBE, "youtube", "sign out", "log out", section = "Account"),
    e("Skip sponsors", YOUTUBE, "sponsorblock", section = "Playback"),
    e("Video quality", YOUTUBE, "youtube quality", "resolution", section = "Playback"),
    e("Play signed in", YOUTUBE, "cookies", "browser", "members-only", "age-restricted", "yt-dlp", section = "Playback"),
    e("Autoplay next video", YOUTUBE, "youtube", "up next", section = "Playback"),
    e("Add to YouTube history", YOUTUBE, "history", "watch time", section = "Playback"),
    e("Show dislike counts", YOUTUBE, "return youtube dislike", section = "Playback"),
    e("SponsorBlock segments", YOUTUBE, "sponsorblock", "segments", "skip", "ask"),
    e("What happens with each kind of segment", YOUTUBE, "sponsorblock", "skip", "ask", "seek bar", section = "SponsorBlock segments"),
    e("Show Shorts", YOUTUBE, "shorts", section = "Feeds"),
    e("Show live streams", YOUTUBE, "live", section = "Feeds"),
    e("Hide watched videos", YOUTUBE, "watched", section = "Feeds"),
    e("YouTube row on Home", YOUTUBE, "subscriptions row", "home", section = "Feeds"),
    e("Community titles and thumbnails", YOUTUBE, "dearrow", "clickbait", section = "Feeds"),

    // System
    e("Experience mode", ADVANCED, "essential", "advanced", "simple", "all settings", "mode"),
    e("First-run setup", ADVANCED, "wizard", "setup", "onboarding", "welcome"),
    e("Check for updates", ABOUT, "update", "new version", "github", section = "Updates", essential = true),
    e("Include beta releases", ABOUT, "beta", "pre-release", section = "Updates"),
    e("Check now", ABOUT, "update", section = "Updates", essential = true),
    e("Settings folder", ABOUT, "config", "files", "~/.config"),
    e("fetch:// links", ABOUT, "deep links", "xdg", "url handler", section = "Links"),
    e("stremio:// links", ABOUT, "deep links", "addon install", "xdg", section = "Links"),
    e("Privacy Policy", ABOUT, "privacy", "telemetry", section = "Legal", essential = true),
    e("Licenses & Attribution", ABOUT, "licenses", "open source", section = "Legal", essential = true),
    e("Source code", ABOUT, "github", "repository", section = "Legal")
) +
    // Skip Segments › Automatic Skipping: one row per type, titled by autoSkipTitle.
    SegmentType.autoSkippable.map { type ->
        val words = when (type) {
            SegmentType.INTRO -> arrayOf("skip intro", "opening", "op", "introdb")
            SegmentType.RECAP -> arrayOf("skip recap", "previously")
            SegmentType.OUTRO -> arrayOf("skip outro", "credits", "ending", "ed")
            else -> arrayOf("skip credits", "movie credits", "post-credits")
        }
        e(autoSkipTitle(type).first, SKIP_SEGMENTS, "auto skip", *words, section = "Automatic Skipping")
    } +
    // Tracking: a row per service.
    TrackingService.entries.map { service ->
        e(service.label, TRACKING, "scrobble", "watchlist", "connect", "history", "disconnect", *if (service == TrackingService.SIMKL) arrayOf("anime") else emptyArray())
    } +
    // YouTube › SponsorBlock segments: a row per kind, as the page titles them.
    SponsorBlockCategory.entries.map { category ->
        e(category.label.replaceFirstChar { it.titlecase() }, YOUTUBE, "sponsorblock", "segment", section = "SponsorBlock segments")
    }

/** Settings search, as on TV: every word must appear in the title, its page, section or keywords. */
object SettingsSearch {
    /**
     * The entries [query] finds among those [visible], best first: titles that start with the
     * query, then titles that contain it, then keyword and page matches.
     */
    fun search(
        query: String,
        mode: ExperienceMode?,
        hidden: Set<SettingsPage> = emptySet(),
        index: List<SettingsSearchEntry> = settingsSearchIndex
    ): List<SettingsSearchEntry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val words = q.split(Regex("\\s+"))
        return visibleEntries(mode, hidden, index)
            .mapNotNull { entry ->
                // The English and, in another language, the translated text both count.
                val shown = tr(entry.title).lowercase()
                val title = entry.title.lowercase()
                val places = listOf(entry.page.label, entry.page.railPage.label, entry.section.orEmpty())
                val haystack = (listOf(title, shown) + places.map { it.lowercase() } + places.map { tr(it).lowercase() } +
                    entry.keywords.map { it.lowercase() }).joinToString(" | ")
                if (!words.all { it in haystack }) return@mapNotNull null
                val rank = when {
                    title.startsWith(q) || shown.startsWith(q) -> 0
                    title.contains(q) || shown.contains(q) -> 1
                    words.all { it in title } || words.all { it in shown } -> 2
                    entry.keywords.any { it.lowercase().contains(q) } -> 3
                    else -> 4
                }
                rank to entry
            }
            .sortedWith(compareBy<Pair<Int, SettingsSearchEntry>> { it.first }.thenBy { it.second.page.ordinal })
            .map { it.second }
    }

    /**
     * What search looks through in [mode]: entries on pages the rail shows (not [hidden] ones). In Essential, pages it shows only in part keep their
     * [SettingsSearchEntry.essential] rows, as the TV's `essentialSettingsSearchIndex`.
     */
    fun visibleEntries(
        mode: ExperienceMode?,
        hidden: Set<SettingsPage> = emptySet(),
        index: List<SettingsSearchEntry> = settingsSearchIndex
    ): List<SettingsSearchEntry> = index.filter { entry ->
        ExperiencePolicy.isVisible(entry.page, mode) && entry.page !in hidden && entry.page.railPage !in hidden &&
            entry.opens.let { it == null || (ExperiencePolicy.isVisible(it, mode) && it !in hidden) } &&
            (mode != ExperienceMode.ESSENTIAL || entry.page.railPage !in ExperiencePolicy.reducedPages || entry.essential)
    }
}
