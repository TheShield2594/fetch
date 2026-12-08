import { type ReactNode, useContext, useEffect, useMemo, useRef } from "react";
import { Link as RouterLink, Navigate, useNavigate, useSearchParams } from "react-router";
import { Link, Database, Info, Clapperboard, Film, Image, Globe, Star, Sparkles, Bell, Users, Activity, Search, X, ChevronLeft, ChevronRight, UserCircle, UserPlus, ListChecks, Server, Palette, KeyRound, CalendarPlus, LogIn, Lock, Tags } from "lucide-react";
import { healthDotClass, healthSummary, type SectionHealth } from "../components/settings/health";
import { useSettingsHealth } from "../hooks/useSettingsHealth";
import { ErrorBoundary } from "../components/ErrorBoundary";
import { DotSpinner } from "../components/DotSpinner";
import { AccountSettings } from "../components/settings/AccountSettings";
import { InvitesSettings } from "../components/settings/InvitesSettings";
import { WebhookSettings } from "../components/settings/WebhookSettings";
import { AccessTokensSettings } from "../components/settings/AccessTokensSettings";
import { SingleSignOnSettings } from "../components/settings/SingleSignOnSettings";
import { CalendarFeedSettings } from "../components/settings/CalendarFeedSettings";
import { MediaServersSettings } from "../components/settings/MediaServersSettings";
import { useAccount } from "../hooks/useAccount";
import { TraktSettings } from "../components/settings/TraktSettings";
import { TmdbSettings } from "../components/settings/TmdbSettings";
import { OmdbSettings } from "../components/settings/OmdbSettings";
import { RpdbSettings } from "../components/settings/RpdbSettings";
import { AddonSettings } from "../components/settings/AddonSettings";
import { MdbListSettings, SimklSettings } from "../components/settings/TrackerSignInSettings";
import { MdbListRatingsSettings } from "../components/settings/MdbListRatingsSettings";
import { AiSettings } from "../components/settings/AiSettings";
import { DataSettings } from "../components/settings/DataSettings";
import { PreferencesSettings } from "../components/settings/PreferencesSettings";
import { PushSettings } from "../components/settings/PushSettings";
import { NotificationChannelsSettings } from "../components/settings/NotificationChannelsSettings";
import { ProfileSettings } from "../components/settings/ProfileSettings";
import { AppearanceSettings } from "../components/settings/AppearanceSettings";
import { TagsSettings } from "../components/settings/TagsSettings";
import { JobStatusSettings } from "../components/settings/JobStatusSettings";
import { MetadataSyncSettings } from "../components/settings/MetadataSyncSettings";
import { PAGE_TITLE, SECTION_TITLE } from "../components/typography";
import { PageFrame } from "../components/PageFrame";
import { ProfileContext } from "../hooks/useProfile";
import {
  FRIEND_GROUP_ORDER,
  SECTION_ALIASES,
  SETTINGS_GROUPS,
  SETTINGS_INDEX,
  matchedSettings,
  matchesSearch,
  scopeLabel,
  settingsHref,
  type SettingsIndexEntry,
} from "./settingsIndex";

export { matchesSearch };
export type { SettingsGroup, SettingsScope } from "./settingsIndex";

declare const __APP_VERSION__: string;
const APP_VERSION = typeof __APP_VERSION__ !== "undefined" ? __APP_VERSION__ : "unknown";

export type SettingsSection = SettingsIndexEntry & {
  icon: ReactNode;
  content: ReactNode;
};

/**
 * The sections that moved to the TV page, by the ids `?section=` used for
 * them, so old links and bookmarks land where the settings are now.
 */
export const MOVED_TO_TV = new Set(["devices", "tv-home", "home-folders", "tv-addons", "tv-settings", "tv-overview"]);

function AboutSection() {
  return (
    <div className="space-y-2 text-sm" style={{ color: "var(--text-dim)" }}>
      <p className="text-base font-semibold" style={{ color: "var(--text)" }}>Fetch <span className="font-mono text-accent-text">v{APP_VERSION}</span></p>
      <p className="text-sm">
        Fetch is a player for your TV and the website that runs it. This is where your account lives,
        where you manage the TV and its profiles, and where what you watch, your lists and your history
        are kept in step with the TV app and with Stremio.
      </p>
    </div>
  );
}

/** One section made of two parts, each under its own heading. */
function TwoParts({ first, title, second }: { first: ReactNode; title: string; second: ReactNode }) {
  return (
    <div className="space-y-6">
      {first}
      <div className="space-y-4 border-t pt-6" style={{ borderColor: "var(--border)" }}>
        <h3 className="text-sm font-semibold" style={{ color: "var(--text)" }}>{title}</h3>
        {second}
      </div>
    </div>
  );
}

/** Each section's icon and form, by its id in the index. */
const SECTION_PARTS: Record<string, { icon: ReactNode; content: ReactNode }> = {
  trakt: { icon: <Link size={20} />, content: <TraktSettings /> },
  simkl: { icon: <ListChecks size={20} />, content: <SimklSettings /> },
  mdblist: {
    icon: <ListChecks size={20} />,
    content: <TwoParts first={<MdbListSettings />} title="Ratings" second={<MdbListRatingsSettings />} />,
  },
  "media-servers": {
    icon: <Server size={20} />,
    content: <TwoParts first={<MediaServersSettings />} title="Webhooks" second={<WebhookSettings />} />,
  },
  preferences: { icon: <Globe size={20} />, content: <PreferencesSettings /> },
  tmdb: { icon: <Film size={20} />, content: <TmdbSettings /> },
  omdb: { icon: <Star size={20} />, content: <OmdbSettings /> },
  rpdb: { icon: <Image size={20} />, content: <RpdbSettings /> },
  appearance: { icon: <Palette size={20} />, content: <AppearanceSettings /> },
  tags: { icon: <Tags size={20} />, content: <TagsSettings /> },
  notifications: {
    icon: <Bell size={20} />,
    content: (
      <div className="space-y-6">
        <PushSettings />
        <div className="border-t pt-6" style={{ borderColor: "var(--border)" }}>
          <NotificationChannelsSettings />
        </div>
      </div>
    ),
  },
  data: { icon: <Database size={20} />, content: <DataSettings /> },
  "calendar-feed": { icon: <CalendarPlus size={20} />, content: <CalendarFeedSettings /> },
  addon: { icon: <Clapperboard size={20} />, content: <AddonSettings /> },
  "access-tokens": { icon: <KeyRound size={20} />, content: <AccessTokensSettings /> },
  profile: { icon: <Users size={20} />, content: <ProfileSettings /> },
  account: { icon: <UserCircle size={20} />, content: <AccountSettings /> },
  "single-sign-on": { icon: <LogIn size={20} />, content: <SingleSignOnSettings /> },
  ai: { icon: <Sparkles size={20} />, content: <AiSettings /> },
  "job-status": {
    icon: <Activity size={20} />,
    content: <TwoParts first={<JobStatusSettings />} title="Metadata" second={<MetadataSyncSettings />} />,
  },
  invites: { icon: <UserPlus size={20} />, content: <InvitesSettings /> },
  about: { icon: <Info size={20} />, content: <AboutSection /> },
};

export const SETTINGS_SECTIONS: SettingsSection[] = SETTINGS_INDEX.map((entry) => ({ ...entry, ...SECTION_PARTS[entry.id]! }));

/** The sections an account can see: admin-only ones filtered, and any the server's environment already answers. */
export function visibleSections(health: Record<string, SectionHealth>, options: { isAdmin: boolean }): SettingsSection[] {
  return SETTINGS_SECTIONS.filter((s) => (options.isAdmin || !s.adminOnly) && !health[s.id]?.setByServer);
}

/**
 * The status board's two halves: sources that are set up, with their state,
 * and the ones that aren't, grouped below as "Available". A source whose status
 * could not be read has no entry and sits with the set-up ones without a dot —
 * "we could not ask" is not "not set up".
 */
export function boardTiles(sections: SettingsSection[], health: Record<string, SectionHealth>) {
  const sources = sections.filter((s) => s.source);
  return {
    live: sources.filter((s) => health[s.id] && health[s.id]!.tone !== "idle"),
    unknown: sources.filter((s) => !health[s.id]),
    available: sources.filter((s) => health[s.id]?.tone === "idle"),
  };
}

/** The health of the sources the board shows a tile for, and nothing else: what its summary line counts. */
export function tileHealth(sections: SettingsSection[], health: Record<string, SectionHealth>): Record<string, SectionHealth> {
  const tiles: Record<string, SectionHealth> = {};
  for (const section of sections) {
    const entry = health[section.id];
    if (section.source && entry) tiles[section.id] = entry;
  }
  return tiles;
}

/** The sections a reader who isn't the admin lands on, in order. */
const PROFILE_LANDING = ["appearance", "notifications"];


function HealthMark({ health, className = "" }: { health: SectionHealth; className?: string }) {
  return (
    <span className={`flex min-w-0 items-center gap-1.5 ${className}`}>
      <span aria-hidden="true" className={`${healthDotClass(health.tone)} flex-none`} />
      <span className="meta-row truncate" style={{ color: "var(--text-mute)" }}>{health.label}</span>
    </span>
  );
}

/** One source on the board: its name and state, and the way into its settings. */
function SourceTile({ section, health }: { section: SettingsSection; health: SectionHealth | undefined }) {
  return (
    <li>
      <RouterLink
        to={settingsHref(section.id)}
        className="glass-row flex h-full items-center gap-3 rounded-2xl border p-3.5 transition-[background-color,border-color,transform] duration-base hover:border-[var(--border-strong)] active:scale-[0.98] active:duration-fast focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset"
        style={{ borderColor: "var(--border)", background: "var(--surface)" }}
      >
        <span className="flex h-9 w-9 flex-none items-center justify-center rounded-lg" style={{ background: "var(--surface-strong)", color: "var(--text-mute)" }}>
          {section.icon}
        </span>
        <span className="min-w-0 flex-1">
          <span className="block truncate text-sm font-semibold" style={{ color: "var(--text)" }}>{section.title}</span>
          {/* Words as well as a colour, on every width: the label is the
              answer, the dot is how you spot it in a grid (SC 1.4.1). */}
          {health && <HealthMark health={health} className="mt-0.5" />}
          {/* What it is, for a name like RPDB that doesn't say. */}
          {section.what && (
            <span className="mt-1 line-clamp-2 block text-xs" style={{ color: "var(--text-mute)" }}>{section.what}</span>
          )}
        </span>
        <ChevronRight size={16} className="flex-none" style={{ color: "var(--text-mute)" }} />
      </RouterLink>
    </li>
  );
}

/**
 * The page's lead: every source's state, readable without opening anything.
 *
 * It was one line under the title and a dot on each collapsed row, with the
 * dot's words hidden below `sm`. Now it is the admin's right-hand pane on a
 * desktop until a section is picked; on a phone it is the summary line, over a
 * section list that has every source's dot.
 */
function StatusBoard({ sections, health, summary }: { sections: SettingsSection[]; health: Record<string, SectionHealth>; summary: string }) {
  const { live, unknown, available } = boardTiles(sections, health);
  const setUp = [...live, ...unknown];
  return (
    <section aria-labelledby="settings-board" className="space-y-5">
      <div>
        <h2 id="settings-board" className={SECTION_TITLE} style={{ color: "var(--text)" }}>Status</h2>
        {/*
         * A polite live region because it arrives a moment after the page: the
         * status requests resolve together, and a screen reader that has
         * already moved on should hear the answer rather than have it appear
         * silently behind it.
         */}
        {summary && (
          <p role="status" className="meta-row mt-1" style={{ color: "var(--text-mute)" }}>{summary}</p>
        )}
      </div>
      {/* The tiles are the desktop's right-hand pane. On a phone the section
          list under the board already has every source with its dot, so the
          tiles would say it all twice: the summary line stands in. */}
      <div className="hidden space-y-5 lg:block">
        {setUp.length > 0 && (
          <ul aria-label="Sources in use" className="grid gap-2.5 sm:grid-cols-2 xl:grid-cols-3">
            {setUp.map((section) => <SourceTile key={section.id} section={section} health={health[section.id]} />)}
          </ul>
        )}
        {available.length > 0 && (
          <div>
            <p className="eyebrow mb-2">Available</p>
            <ul aria-label="Available sources" className="grid gap-2.5 sm:grid-cols-2 xl:grid-cols-3">
              {available.map((section) => <SourceTile key={section.id} section={section} health={health[section.id]} />)}
            </ul>
          </div>
        )}
      </div>
    </section>
  );
}

/** The section list, grouped. The rail on a desktop, the index under the board on a phone. */
function SectionNav({
  sections,
  health,
  current,
  query,
}: {
  sections: SettingsSection[];
  health: Record<string, SectionHealth>;
  current: string | null;
  /** The search, if any: results span every group and name what matched. */
  query: string;
}) {
  const searching = query.trim().length > 0;
  // Anyone but the admin is here for their own profile and account first;
  // the apps they can connect come after, and the server's groups not at all.
  const { isAdmin } = useAccount();
  const order = isAdmin ? SETTINGS_GROUPS : FRIEND_GROUP_ORDER.map((id) => SETTINGS_GROUPS.find((g) => g.id === id)!);
  // While searching the results span every group, so a run of one-row
  // headings would be noise rather than structure.
  const groups = searching
    ? [{ id: "results", label: "", items: sections }]
    : order.map((g) => ({ ...g, items: sections.filter((s) => s.group === g.id) })).filter((g) => g.items.length > 0);
  return (
    <nav aria-label="Settings sections" className="space-y-4">
      {groups.map((group) => (
        <div key={group.id}>
          {group.label && <p className="eyebrow mb-1.5 px-3">{group.label}</p>}
          <ul className="space-y-0.5">
            {group.items.map((section) => {
              const active = section.id === current;
              const sectionHealth = health[section.id];
              // What in the section the search found, when it was a setting
              // inside rather than the section's name (#1165).
              const found = searching ? matchedSettings(section, query).slice(0, 3) : [];
              return (
                <li key={section.id}>
                  <RouterLink
                    to={settingsHref(section.id, query)}
                    aria-current={active ? "page" : undefined}
                    className={`flex items-center gap-2.5 rounded-xl px-3 py-2 text-sm [@media(pointer:coarse)]:min-h-11 transition-colors duration-fast focus:outline-none focus-visible:ring-2 focus-visible:ring-focus ${
                      active ? "bg-accent-500/10 font-medium text-accent-text" : "hover:bg-[var(--surface)]"
                    }`}
                    style={active ? undefined : { color: "var(--text-dim)" }}
                  >
                    <span className="flex h-5 w-5 flex-none items-center justify-center [&>svg]:h-4 [&>svg]:w-4" style={{ color: active ? undefined : "var(--text-mute)" }}>
                      {section.icon}
                    </span>
                    <span className="min-w-0 flex-1">
                      <span className="block truncate">{section.title}</span>
                      {found.length > 0 && (
                        <span className="block truncate text-xs" style={{ color: "var(--text-mute)" }}>
                          {found.join(" · ")}
                        </span>
                      )}
                    </span>
                    {sectionHealth && (
                      <>
                        {/* The state in words for the accessible name; the dot is the glance. */}
                        <span className="sr-only">, {sectionHealth.label}</span>
                        <span aria-hidden="true" title={sectionHealth.label} className={`${healthDotClass(sectionHealth.tone)} flex-none`} />
                      </>
                    )}
                  </RouterLink>
                </li>
              );
            })}
          </ul>
        </div>
      ))}
    </nav>
  );
}

/**
 * Whose the open section is, under its heading: "This profile (Alex)", "Your
 * account: every profile", "This server: every account", "This browser only".
 */
function ScopeLine({ section }: { section: SettingsSection }) {
  // Read without `useProfile`, which throws outside a provider: the scope
  // still has words to say without a name.
  const profileName = useContext(ProfileContext)?.profile?.name;
  if (!section.scope) return null;
  return (
    <div className="w-full basis-full text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>
      <p>
        <span className="font-semibold" style={{ color: "var(--text-dim)" }}>Applies to: </span>
        {scopeLabel(section.scope, profileName)}
        {section.adminOnly ? ". Only the admin can change it." : ""}
      </p>
      {/* Where one section holds settings of more than one owner, it says
          which are whose, to everyone (#1164). */}
      {section.scopeNote && <p className="mt-0.5">{section.scopeNote}</p>}
    </div>
  );
}

/** One section, open: its heading, its state and its form. */
function SectionPanel({ section, health, headingRef }: { section: SettingsSection; health: SectionHealth | undefined; headingRef?: React.Ref<HTMLHeadingElement> }) {
  const headingId = `settings-section-${section.id}`;
  return (
    <section
      aria-labelledby={headingId}
      className="glass-panel content-in rounded-2xl border p-5 shadow-e1 sm:p-6"
      style={{ borderColor: "var(--border)", background: "var(--surface)" }}
    >
      <header className="mb-5 flex flex-wrap items-center gap-3">
        <span className="flex h-9 w-9 flex-none items-center justify-center rounded-lg" style={{ background: "var(--surface-strong)", color: "var(--text-mute)" }}>
          {section.icon}
        </span>
        <h2 id={headingId} ref={headingRef} tabIndex={-1} className={`min-w-0 flex-1 focus:outline-none ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>
          {section.title}
        </h2>
        {health && !section.ownsStatus && <HealthMark health={health} />}
        {section.scope && <ScopeLine section={section} />}
        {section.what && (
          <p className="w-full text-sm [text-wrap:pretty]" style={{ color: "var(--text-dim)" }}>{section.what}</p>
        )}
      </header>
      {/* One section failing leaves the rest of Settings, and its menu,
          working: the error is a line in this pane. */}
      <ErrorBoundary key={section.id} variant="section" name={`${section.title} settings`}>
        {section.content}
      </ErrorBoundary>
    </section>
  );
}

/**
 * The settings page: a status board of every source, and every section with
 * its own address.
 *
 * It was a narrow column of collapsed accordions across three tabs, opening on
 * a change-password form. Now the board leads, the sections are grouped by
 * what they are for, and from `lg` the page is two panes: the section list on
 * the left and the section on the right. `?section=<id>` names what is open —
 * the rail's source rows and Stremio's Configure button both link straight to
 * one.
 */
export function SettingsPage() {
  // `sections` is shared with the rail, whose Settings row carries the worst
  // of them as a dot — see the provider note in useSettingsHealth. It is re-asked
  // here, because this page is the status board: a reader who navigated to it
  // deliberately is owed what is true now.
  const { sections: health, refresh: refreshHealth } = useSettingsHealth();
  useEffect(() => { refreshHealth(); }, [refreshHealth]);
  const [searchParams, setSearchParams] = useSearchParams();
  const navigate = useNavigate();
  // The search is in the address (#1165): Back from a section returns to its
  // results, and a search can be shared or reloaded.
  const query = searchParams.get("q") ?? "";
  const searching = query.trim().length > 0;

  const { isAdmin, ready } = useAccount();
  const allowed = useMemo(() => visibleSections(health, { isAdmin }), [health, isAdmin]);
  const listed = searching
    ? allowed.filter((s) => matchesSearch(s, query))
    : allowed.filter((s) => isAdmin || !s.advanced);

  // A section the account can't see — a key the server's environment holds, a
  // name nothing answers to — falls back to the board rather than to an empty
  // pane. An admin-only link says so instead (#1166). One folded into another
  // (#1164) opens where its settings are now.
  const sectionParam = searchParams.get("section");
  const sectionId = sectionParam !== null ? (SECTION_ALIASES[sectionParam] ?? sectionParam) : null;
  const current = allowed.find((s) => s.id === sectionId) ?? null;
  const movedToTv = sectionId !== null && MOVED_TO_TV.has(sectionId);
  // Known whatever the account is, so the hold below can say what is opening
  // and the blocked card can borrow the section's own name (#1166).
  const knownSection = sectionId !== null ? (SETTINGS_SECTIONS.find((s) => s.id === sectionId) ?? null) : null;
  // What Settings opens on with no section named: the admin's status board,
  // or for everyone else their own profile's look and notifications.
  const landing = isAdmin ? [] : allowed.filter((s) => PROFILE_LANDING.includes(s.id));

  /**
   * Typing a search. Beside the list (from `lg`) it filters the list and
   * leaves the open section where it is. On a phone, which shows one thing at
   * a time, it closes the open section for the results, as a step Back undoes.
   */
  const setQuery = (next: string, { showResults = false }: { showResults?: boolean } = {}) => {
    const params = new URLSearchParams(searchParams);
    if (next) params.set("q", next);
    else params.delete("q");
    if (showResults && current && next.trim()) {
      params.delete("section");
      navigate({ search: `?${params.toString()}` });
      return;
    }
    setSearchParams(params, { replace: true });
  };

  // Focus follows a pick to the section's heading, so a keyboard or screen
  // reader user lands on what they chose rather than back at the top of the
  // list. Not on the first render: arriving by link is not a pick.
  const headingRef = useRef<HTMLHeadingElement>(null);
  const firstRender = useRef(true);
  useEffect(() => {
    if (firstRender.current) {
      firstRender.current = false;
      return;
    }
    if (current) headingRef.current?.focus({ preventScroll: false });
  }, [current]);

  // Empty until the status requests land, and empty again if every one of them
  // failed — in which case saying nothing is right, because the alternative is
  // reporting a health the page could not actually read.
  //
  // It counts only what the board has a tile for: Sync status is a section,
  // not a source, and a key the server's environment holds has no section to
  // open, so counting either let "N need a look" disagree with the tiles (#1154).
  const summary = healthSummary(tileHealth(allowed, health));

  const searchBox = (options: { showResults?: boolean } = {}) => (
    <div className="relative">
      <Search size={16} className="pointer-events-none absolute left-4 top-1/2 -translate-y-1/2" style={{ color: "var(--text-mute)" }} />
      <input
        type="text"
        value={query}
        onChange={(e) => setQuery(e.target.value, options)}
        onKeyDown={(e) => {
          if (e.key === "Escape") setQuery("");
        }}
        placeholder="Search settings…"
        aria-label="Search settings"
        enterKeyHint="search"
        className="w-full rounded-full py-2.5 pl-11 pr-11 text-sm placeholder:text-[var(--text-mute)] field-control transition-[border-color,box-shadow] duration-base"
        style={{ borderWidth: 1, borderStyle: "solid", borderColor: "var(--border-field)", background: "var(--bg-0)", color: "var(--text)" }}
      />
      {searching && (
        <button
          type="button"
          onClick={() => setQuery("")}
          aria-label="Clear search"
          className="absolute right-2 top-1/2 -translate-y-1/2 rounded-full p-1.5 transition-colors hover:bg-[var(--surface-strong)]"
          style={{ color: "var(--text-mute)" }}
        >
          <X size={16} />
        </button>
      )}
    </div>
  );

  const searchStatus = searching && (
    <div className="px-3 text-sm" style={{ color: "var(--text-dim)" }}>
      <p role="status">
        {listed.length === 0
          ? `No settings match "${query.trim()}".`
          : `${listed.length} ${listed.length === 1 ? "section" : "sections"} match.`}
      </p>
      {/* A way on from nothing: the whole list again. */}
      {listed.length === 0 && (
        <button type="button" onClick={() => setQuery("")} className="mt-1 font-medium text-accent-text underline-offset-2 hover:underline focus:outline-none focus-visible:underline">
          Show all settings
        </button>
      )}
    </div>
  );

  if (movedToTv) {
    return <Navigate to={sectionId === "devices" ? "/tv" : `/tv?section=${encodeURIComponent(sectionId)}`} replace />;
  }

  // #1166: until /me answers, neither pane is honest for a named section — an
  // admin would see the board flash before their section opens, and anyone
  // else would see it before the admin-only word arrives. Hold the page on
  // what is coming rather than show either. With no section named, the index
  // is true for whoever arrives, so it is not held.
  if (sectionId !== null && !ready) {
    return (
      <PageFrame>
        <h1 className={PAGE_TITLE} style={{ color: "var(--text)" }}>Settings</h1>
        <p className="mt-6 flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
          <DotSpinner size={16} /> {knownSection ? `Opening ${knownSection.title}…` : "Opening…"}
        </p>
      </PageFrame>
    );
  }

  // #1166: a link to an admin-only section opened by someone who isn't the
  // admin says so, rather than quietly falling back to where Settings opens.
  const adminBlocked =
    knownSection !== null && knownSection.adminOnly && !isAdmin && !current ? knownSection : null;

  return (
    // The wide frame, not the reading one: from `lg` this is two panes, and the
    // section pane is what the reading width is for. Left-aligned like every
    // other page, so the title doesn't move between routes.
    <PageFrame>
      <h1 className={`${PAGE_TITLE} ${current ? "sr-only lg:not-sr-only" : ""}`} style={{ color: "var(--text)" }}>Settings</h1>
      <div className="mt-4 lg:grid lg:grid-cols-[15rem_minmax(0,1fr)] lg:gap-8">
        {/* The list. From `lg` always beside the content; below it, only on
            the index — a phone shows one thing at a time. */}
        {/* Flows with the page. It was sticky with a scroll of its own, which
            hid the last six sections (Account, Invites, About…) below a fold
            with nothing to say there was more: the page beside it was too
            short to scroll, so the list just seemed to end at Profiles. */}
        <aside className="hidden space-y-4 lg:block lg:pb-4">
          {searchBox()}
          {searchStatus}
          <SectionNav sections={listed} health={health} current={current?.id ?? null} query={query} />
        </aside>

        <div className="min-w-0 space-y-6">
          {/* The phone's search, on the index and over an open section alike
              (#1165): it was hidden while a section was open. One element in
              both, so typing over a section keeps the keyboard up as the
              results replace it. */}
          <div className="space-y-4 lg:hidden">
            {searchBox({ showResults: true })}
            {!current && searchStatus}
          </div>
          {current ? (
            <>
              <RouterLink
                to={searching ? `/settings?q=${encodeURIComponent(query.trim())}` : "/settings"}
                className="inline-flex items-center gap-1 rounded-lg py-1 text-sm font-medium text-accent-text focus:outline-none focus-visible:ring-2 focus-visible:ring-focus lg:hidden"
              >
                <ChevronLeft size={16} /> {searching ? "Results" : "Settings"}
              </RouterLink>
              <SectionPanel key={current.id} section={current} health={health[current.id]} headingRef={headingRef} />
            </>
          ) : adminBlocked ? (
            <>
              {/* #1166: the same card a section opens in, with the section's
                  own name and icon, so the link lands on something true. The
                  list below keeps a phone able to pick something else. */}
              <div
                className="glass-panel content-in rounded-2xl border p-5 shadow-e1 sm:p-6"
                style={{ borderColor: "var(--border)", background: "var(--surface)" }}
              >
                <header className="mb-5 flex flex-wrap items-center gap-3">
                  <span className="flex h-9 w-9 flex-none items-center justify-center rounded-lg" style={{ background: "var(--surface-strong)", color: "var(--text-mute)" }}>
                    <Lock size={20} />
                  </span>
                  <h2 className={`min-w-0 flex-1 ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>
                    {adminBlocked.title}
                  </h2>
                </header>
                <p className="text-sm" style={{ color: "var(--text-dim)" }}>
                  This section is for the household's admin — ask them to open it, or pick another
                  section from the list.
                </p>
              </div>
              <div className="lg:hidden">
                <SectionNav sections={listed} health={health} current={null} query={query} />
              </div>
            </>
          ) : (
            <>
              {!searching &&
                (landing.length > 0 ? (
                  // Anyone but the admin opens Settings for their own profile:
                  // how Fetch looks and what it tells them, not the household's
                  // keys. Those sections are right here, open.
                  <div className="space-y-6">
                    {landing.map((section) => (
                      <SectionPanel key={section.id} section={section} health={health[section.id]} />
                    ))}
                  </div>
                ) : (
                  <StatusBoard sections={allowed} health={health} summary={summary} />
                ))}
              <div className="lg:hidden">
                <SectionNav sections={listed} health={health} current={null} query={query} />
              </div>
            </>
          )}
        </div>
      </div>
    </PageFrame>
  );
}
