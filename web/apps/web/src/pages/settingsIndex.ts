/**
 * What Settings holds, as data: each section's address, group, scope and the
 * words it is found by, without its form. The Settings page draws the sections
 * from it; the command palette searches it, so a setting can be reached from
 * anywhere without loading every section's code.
 */

/**
 * Where a section sits. Grouped by what a reader is there to do rather than by
 * the old Preferences / Integrations & Data / TV tabs, which put an account's
 * password, the TV pairing list and the AI switch side by side under
 * "Preferences".
 */
export type SettingsGroup = "sources" | "metadata" | "profile" | "connections" | "account" | "server" | "about";

export const SETTINGS_GROUPS: { id: SettingsGroup; label: string }[] = [
  { id: "sources", label: "Connected apps" },
  { id: "metadata", label: "Metadata" },
  // The reader's profile, the addresses other apps read it through, the
  // account its profiles share, and the server every account shares.
  { id: "profile", label: "This profile" },
  { id: "connections", label: "Feeds & tokens" },
  { id: "account", label: "Your account" },
  { id: "server", label: "This server (admin)" },
  { id: "about", label: "About" },
];

/** The groups in the order a friend meets them: theirs first. */
export const FRIEND_GROUP_ORDER: SettingsGroup[] = ["profile", "account", "sources", "connections", "metadata", "server", "about"];

/**
 * Whose a setting is. Settings used to mix all four without saying so: Trakt is
 * signed in per profile, the region is the account's, the metadata language
 * the server's, and the idle lock this browser's.
 */
export type SettingsScope = "profile" | "account" | "server" | "browser";

/** The scope in words, as the section's header says it. */
export function scopeLabel(scope: SettingsScope, profileName?: string | undefined): string {
  switch (scope) {
    case "profile":
      return profileName ? `This profile (${profileName})` : "This profile";
    case "account":
      return "Your account: every profile";
    case "server":
      return "This server: every account";
    case "browser":
      return "This browser only";
  }
}

export type SettingsIndexEntry = {
  /** Also the section's address: `/settings?section=<id>`. */
  id: string;
  group: SettingsGroup;
  /** The service's name and nothing else, where the section is a service. */
  title: string;
  /**
   * What the service is, in a line, for a name that doesn't say it: "OMDb"
   * means nothing until you are told it is where the review scores come from.
   */
  what?: string;
  /**
   * The section draws its own connected/not-connected line, so its header
   * doesn't repeat it (Trakt said "Connected" twice).
   */
  ownsStatus?: true;
  /** Extra terms the section should be findable by; the title is always searched. */
  keywords: string;
  /**
   * The settings inside, by the names they have on screen (#1165): searched
   * like the keywords, and named under a result, so "two-factor" finds
   * Account and says what in it matched.
   */
  settings: string[];
  /** Whose it is; absent for About, which is nobody's. */
  scope?: SettingsScope;
  /** A line under the scope, where one section holds settings of more than one. */
  scopeNote?: string;
  /**
   * A tile on the status board: something history, artwork or ratings come
   * from, whose state is worth reading without opening it.
   */
  source?: true;
  /**
   * Install-wide settings every account shares, which only the admin may
   * change (the server refuses anyone else). Hidden from other accounts.
   */
  adminOnly?: true;
  /**
   * Plumbing a friend rarely needs (tokens, the Stremio addon, an AI
   * provider): left out of the section list for anyone but the admin, while
   * still found by searching Settings and still opened by a link to it.
   */
  advanced?: true;
};

export const SETTINGS_INDEX: SettingsIndexEntry[] = [
  // Where history comes from. They lead because they are what the page is
  // usually opened to check: everything after is configuration, and these are
  // the ones that can quietly stop working.
  {
    id: "trakt",
    ownsStatus: true,
    what: "Keeps your watch history, ratings and lists in step with your Trakt account.",
    group: "sources",
    scope: "profile",
    source: true,
    title: "Trakt",
    keywords: "scrobble import watchlist history oauth sync",
    settings: ["Connect Trakt", "Sync now", "Import watch history", "Disconnect Trakt"],
  },
  {
    id: "simkl",
    what: "Keeps your watch history and watchlist in step with your Simkl account.",
    group: "sources",
    scope: "profile",
    source: true,
    title: "Simkl",
    keywords: "simkl tracker scrobble watched history plan to watch watchlist anime sign in code",
    settings: ["Sign in to Simkl", "Sync now", "Disconnect Simkl"],
  },
  {
    // The tracker sign-in and the review scores it reads were two sections
    // with one name (#1164); they are one service.
    id: "mdblist",
    what: "Keeps your watch history and watchlist in step with your MDBList account, and adds its review scores to titles.",
    group: "sources",
    scope: "profile",
    source: true,
    title: "MDBList",
    keywords:
      "mdblist tracker scrobble watched history watchlist sign in code ratings api key imdb trakt tmdb rotten tomatoes audience letterboxd metacritic myanimelist mal order detail",
    settings: [
      "Sign in to MDBList",
      "Sync now",
      "Disconnect MDBList",
      "MDBList API key",
      "Show MDBList ratings on detail pages",
      "Ratings to show, in order",
    ],
  },
  {
    // Signing in to a media server and its webhook were two sections for the
    // same three servers (#1164).
    id: "media-servers",
    what: "Logs what you watch on Plex, Jellyfin or Emby here, by signing in or by a webhook.",
    group: "sources",
    scope: "profile",
    scopeNote: "Signing in is this profile's. The webhook key is your account's, for every profile.",
    source: true,
    title: "Media servers",
    keywords: "plex jellyfin emby media server sign in link code watched progress resume library webhook scrobble key",
    settings: ["Sign in to Plex", "Sign in to Jellyfin", "Sign in to Emby", "Libraries to read", "Webhook URL", "Webhook key"],
  },
  // What titles look like once they arrive.
  {
    id: "preferences",
    group: "metadata",
    scope: "account",
    scopeNote: "Region and spoiler protection are your account's. The metadata language is the server's, and only the admin changes it.",
    title: "Language & region",
    keywords: "language locale translation streaming region country spoiler protection tmdb metadata",
    settings: ["Metadata language", "Streaming region", "Spoiler protection"],
  },
  {
    id: "tmdb",
    what: "The Movie Database: where posters, descriptions and cast come from.",
    adminOnly: true,
    group: "metadata",
    scope: "server",
    source: true,
    title: "TMDB",
    keywords: "the movie database api key posters metadata artwork cast",
    settings: ["TMDB API key"],
  },
  {
    id: "omdb",
    what: "Adds IMDb, Rotten Tomatoes and Metacritic scores to titles.",
    adminOnly: true,
    group: "metadata",
    scope: "server",
    source: true,
    title: "OMDb",
    keywords: "omdb imdb rotten tomatoes metacritic scores ratings api key",
    settings: ["OMDb API key"],
  },
  {
    id: "rpdb",
    what: "Rating Poster Database: puts score badges on poster artwork, here and in Stremio.",
    adminOnly: true,
    group: "metadata",
    scope: "server",
    source: true,
    title: "RPDB",
    keywords: "rating poster database posters artwork images api key",
    settings: ["RPDB API key"],
  },
  // The reader's own profile.
  {
    id: "appearance",
    group: "profile",
    scope: "profile",
    title: "Appearance",
    keywords: "theme themes dark light colour color glass midnight matinee install app pwa home screen week starts day sunday monday saturday calendar grid language languages locale translation english keyboard shortcuts keys speech",
    settings: ["Theme", "Language", "Single-key shortcuts", "Week starts on", "Install the app"],
  },
  // The profile's tags, made from the title panel and tidied here (#1117).
  {
    id: "tags",
    group: "profile",
    scope: "profile",
    title: "Tags",
    keywords: "tags tag labels label rename delete organise organize browse filter",
    settings: ["Rename a tag", "Delete a tag"],
  },
  {
    id: "notifications",
    group: "profile",
    scope: "profile",
    // Browser alerts are the browser's, sent to one profile at a time (#1152).
    scopeNote: "Notification channels are this profile's. Browser notifications belong to this browser, which gets one profile's alerts at a time.",
    title: "Notifications",
    keywords: "push alerts episode reminders subscribe browser ntfy gotify discord webhook channels",
    settings: ["Browser notifications", "Notification channels", "Episode alerts"],
  },
  {
    id: "data",
    group: "profile",
    scope: "profile",
    title: "Data",
    keywords: "export import backup restore wipe letterboxd imdb csv json",
    settings: [
      "Export this profile",
      "Import a Fetch export",
      "Import watch history",
      "Import from Stremio",
      "Clear watch history",
      "Clear ratings",
      "Possible duplicate watches",
    ],
  },
  // The addresses other apps read the profile or the account through: one
  // place for a calendar app, Stremio and a script (#1164).
  {
    id: "calendar-feed",
    group: "connections",
    scope: "profile",
    title: "Calendar feed",
    keywords: "calendar ical ics feed subscribe phone google apple outlook upcoming episodes release dates",
    settings: ["Calendar feed address"],
  },
  // Per profile, like the calendar feed: each profile has its own manifest URL
  // and picks its own catalogs, and the API lets any member set theirs.
  {
    id: "addon",
    advanced: true,
    group: "connections",
    scope: "profile",
    title: "Stremio addon",
    keywords: "stremio catalogs manifest install url",
    settings: ["Manifest URL", "Catalogs", "Change this profile's addon URL"],
  },
  {
    id: "access-tokens",
    advanced: true,
    group: "connections",
    scope: "account",
    title: "Access tokens",
    keywords: "access token personal api key script home assistant integration automation bearer read-only revoke",
    settings: ["New access token", "Revoke access token"],
  },
  // The account its profiles share. Profiles are the account's: every
  // profile in it, though the idle lock inside is this browser's (it says so).
  {
    id: "profile",
    group: "account",
    scope: "account",
    scopeNote: "Profiles are your account's. Locking PIN profiles after a while is this browser's choice only.",
    title: "Profiles",
    keywords: "profiles users household switch rename pin lock delete avatar idle kids",
    settings: ["Add profile", "Edit profile", "PIN", "Lock PIN profiles after inactivity"],
  },
  {
    id: "account",
    group: "account",
    scope: "account",
    title: "Account",
    keywords:
      "sign in sign out log out password username login sessions devices browsers sign out everywhere activity log security delete account",
    settings: [
      "Change username",
      "Change password",
      "Two-factor sign-in",
      "Recovery codes",
      "Where you're signed in",
      "Recent activity",
      "Delete account",
    ],
  },
  {
    id: "single-sign-on",
    group: "account",
    scope: "account",
    title: "Single sign-on",
    keywords: "sso oidc openid connect authelia authentik pocket-id keycloak link provider sign in with",
    settings: ["Link a sign-in provider", "Unlink"],
  },
  {
    // Its on/off is its own (#1164): a saved provider turns AI picks on,
    // Remove turns them off. There used to be a separate per-browser
    // "Extras" switch that only showed or hid this section.
    id: "ai",
    advanced: true,
    group: "account",
    scope: "account",
    what: "Picks on Discover from an AI model you choose, and an image provider for Home folder covers. On once a provider is saved; Remove turns them off.",
    title: "AI recommendations",
    keywords: "llm openai gemini groq nvidia ollama openrouter model provider suggestions extras ai picks on off image generation cover dall-e gpt-image",
    settings: ["AI provider", "Model", "Test connection", "Raw JSON configuration", "Image generation"],
  },
  // This server: what it offers and to whom, and how its own work is going.
  {
    id: "job-status",
    adminOnly: true,
    group: "server",
    scope: "server",
    title: "Sync status",
    keywords: "background jobs scheduled sync failures errors trakt scrobble refresh metadata tmdb posters re-fetch sync all metadata",
    settings: ["Scheduled jobs", "Refresh stalest metadata"],
  },
  {
    id: "invites",
    adminOnly: true,
    group: "server",
    scope: "server",
    title: "Invites & accounts",
    keywords: "invite friend share sign up users accounts members remove reset password temporary admin transfer",
    settings: ["Invite link", "Temporary password", "Make admin", "Remove two-factor", "Remove account"],
  },
  {
    id: "about",
    group: "about",
    title: "About",
    keywords: "version build release fetch policy data legal credits tmdb attribution licences",
    settings: ["Privacy", "Open-source licenses"],
  },
];

/**
 * Old addresses of sections that were folded into others (#1164), so links and
 * bookmarks land where the settings are now.
 */
export const SECTION_ALIASES: Record<string, string> = {
  "media-server-webhooks": "media-servers",
  "mdblist-ratings": "mdblist",
  extras: "ai",
};

const termsOf = (query: string) => query.trim().toLowerCase().split(/\s+/).filter(Boolean);

/** Every whitespace-separated term has to appear in the title, the keywords or a setting's name. */
export function matchesSearch(section: Pick<SettingsIndexEntry, "title" | "keywords" | "settings">, query: string): boolean {
  const terms = termsOf(query);
  if (terms.length === 0) return true;
  const haystack = `${section.title} ${section.keywords} ${section.settings.join(" ")}`.toLowerCase();
  return terms.every((term) => haystack.includes(term));
}

/**
 * The settings in a section whose own name has every term, to name under the
 * result: what in the section the search found. Empty when the match was the
 * section's title or keywords alone.
 */
export function matchedSettings(section: Pick<SettingsIndexEntry, "settings">, query: string): string[] {
  const terms = termsOf(query);
  if (terms.length === 0) return [];
  return section.settings.filter((setting) => terms.every((term) => setting.toLowerCase().includes(term)));
}

/** The address of a section, carrying a search along so Back returns to its results. */
export function settingsHref(id: string, query = ""): string {
  const q = query.trim();
  return `/settings?section=${encodeURIComponent(id)}${q ? `&q=${encodeURIComponent(q)}` : ""}`;
}
