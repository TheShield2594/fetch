import { type ReactNode, useContext, useEffect, useId, useRef, useState } from "react";
import { Link, useSearchParams } from "react-router";
import { Activity, Captions, ChevronLeft, ChevronRight, Clapperboard, FolderTree, LayoutList, LayoutTemplate, LifeBuoy, ListFilter, Monitor, Palette, Puzzle, Share2, SlidersHorizontal, Wand2, X } from "lucide-react";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { DevicesSettings } from "../components/settings/DevicesSettings";
import { HomeLayoutSettings } from "../components/tv/HomeLayoutSettings";
import { HomeFoldersSettings } from "../components/tv/HomeFoldersSettings";
import { TvAddonsSettings } from "../components/tv/TvAddonsSettings";
import { TvSettingsForm } from "../components/tv/TvSettingsForm";
import { TvOverview } from "../components/tv/TvOverview";
import { SECTION_TITLE } from "../components/typography";
import { ProfileContext } from "../hooks/useProfile";
import { api, type Profile } from "../api";
import { SelectField } from "../components/SelectField";
import { TvProfileContext } from "../components/tv/TvProfileContext";
import { isKidsProfile, readableHere } from "../utils/setupShare";

export type TvSection = {
  /** Also the section's address: `/tv?section=<id>`, the ids Settings used. */
  id: string;
  title: string;
  /** One line on the tile: what the section changes. */
  blurb: string;
  icon: ReactNode;
  /** Whose it is: the open profile's, or every profile on the account. */
  scope: "profile" | "account";
  content: ReactNode;
};

/**
 * Everything about the TV, under one destination.
 *
 * It was the third group of Settings, between Metadata and This profile, and
 * pairing was a row inside it — so the device the website exists to manage was
 * four taps from anywhere, and a person who installed the server for their TV
 * was never offered it. Home rows, Home folders, addons and playback are what
 * this profile looks like on the TV, with its appearance, layout, playback,
 * subtitle, stream and metadata settings; Synced data is every profile's.
 */
export const TV_SECTIONS: TvSection[] = [
  {
    id: "tv-home",
    title: "Home rows",
    blurb: "Which rows the TV's Home screen shows, and in what order.",
    icon: <LayoutList size={20} />,
    scope: "profile",
    content: <HomeLayoutSettings />,
  },
  {
    id: "home-folders",
    title: "Home folders",
    blurb: "Rows of your own, built from lists, catalogs and searches.",
    icon: <FolderTree size={20} />,
    scope: "profile",
    content: <HomeFoldersSettings />,
  },
  {
    id: "tv-addons",
    title: "Addons",
    blurb: "The addons the TV finds streams and catalogs with.",
    icon: <Puzzle size={20} />,
    scope: "profile",
    content: <TvAddonsSettings />,
  },
  {
    id: "tv-appearance",
    title: "Appearance",
    blurb: "Colour theme, AMOLED black, font, and Essential or Advanced.",
    icon: <Palette size={20} />,
    scope: "profile",
    content: <TvSettingsForm section="appearance" />,
  },
  {
    id: "tv-layout",
    title: "Layout",
    blurb: "Hero, posters, Continue Watching, detail pages and trailers.",
    icon: <LayoutTemplate size={20} />,
    scope: "profile",
    content: <TvSettingsForm section="layout" />,
  },
  {
    // `tv-settings` was the one page of TV settings, so old links keep landing on playback.
    id: "tv-settings",
    title: "Playback",
    blurb: "Auto-play, the next episode, the player's controls and audio.",
    icon: <SlidersHorizontal size={20} />,
    scope: "profile",
    content: <TvSettingsForm section="playback" />,
  },
  {
    id: "tv-subtitles",
    title: "Subtitles",
    blurb: "Subtitle languages, size, colours and an HDR style.",
    icon: <Captions size={20} />,
    scope: "profile",
    content: <TvSettingsForm section="subtitles" />,
  },
  {
    id: "tv-streams",
    title: "Streams",
    blurb: "How the best match is ranked, and the stream list's badges.",
    icon: <ListFilter size={20} />,
    scope: "profile",
    content: <TvSettingsForm section="streams" />,
  },
  {
    id: "tv-content",
    title: "Content and metadata",
    blurb: "TMDB details, how far back Continue Watching goes, recommendations.",
    icon: <Clapperboard size={20} />,
    scope: "profile",
    content: <TvSettingsForm section="content" />,
  },
  {
    id: "tv-overview",
    title: "Synced data",
    blurb: "What each profile has on the TV, and the server's health.",
    icon: <Activity size={20} />,
    scope: "account",
    content: <TvOverview />,
  },
];

const HUB_TITLE_ID = "tv-hub-title";

/**
 * Short names a person (or an old link) might use for a section (#1051). The
 * ids are the addresses; these resolve to them.
 */
const SECTION_ALIASES: Record<string, string> = {
  home: "tv-home",
  folders: "home-folders",
  addons: "tv-addons",
  appearance: "tv-appearance",
  layout: "tv-layout",
  playback: "tv-settings",
  subtitles: "tv-subtitles",
  streams: "tv-streams",
  content: "tv-content",
  metadata: "tv-content",
  overview: "tv-overview",
  synced: "tv-overview",
};

/**
 * `?section=` as one of the sections (#1051): the id itself, then one of its
 * obvious short names, then the id with the `tv-` prefix added. Anything else
 * is unknown, and the page says so instead of silently showing the hub.
 */
function resolveTvSection(
  param: string | null
): { section: TvSection | null; canonicalId: string | null; unknown: boolean } {
  if (param === null) return { section: null, canonicalId: null, unknown: false };
  const exact = TV_SECTIONS.find((s) => s.id === param);
  if (exact) return { section: exact, canonicalId: null, unknown: false };
  const aliasId = SECTION_ALIASES[param] ?? (param.startsWith("tv-") ? null : `tv-${param}`);
  const aliased = aliasId ? TV_SECTIONS.find((s) => s.id === aliasId) : undefined;
  if (aliased) return { section: aliased, canonicalId: aliased.id, unknown: false };
  return { section: null, canonicalId: null, unknown: true };
}

/** `/tv` with these query values, keeping the profile being set up when it isn't the open one. */
const tvLink = (params: Record<string, string>, setupProfileId: string | null): string => {
  const query = new URLSearchParams(params);
  if (setupProfileId) query.set("profile", setupProfileId);
  const text = query.toString();
  return text ? `/tv?${text}` : "/tv";
};

/** "Mia (kids profile)", "Ben (has a PIN)": a profile as the picker lists it. */
const optionLabel = (profile: Profile): string => {
  const notes = [isKidsProfile(profile) && "kids profile", !readableHere(profile) && "has a PIN"].filter(Boolean);
  return notes.length > 0 ? `${profile.name} (${notes.join(", ")})` : profile.name;
};

/**
 * Whose TV is being set up: the open profile, or any other profile on the
 * account, so one person can set up the whole household's Home screens,
 * addons and settings from here. A kids profile can't open this page itself,
 * so this is its only way in on the website. Each profile's TVs pick up the
 * changes on their next sync. One with a PIN this browser hasn't been given
 * is listed but can't be picked.
 */
function SetupProfilePicker({
  you,
  others,
  value,
  onChange,
  label = "Setting up",
}: {
  you: string | null;
  others: Profile[];
  value: string;
  onChange: (profileId: string) => void;
  label?: string;
}) {
  const id = useId();
  return (
    <span className="inline-flex flex-wrap items-center gap-x-2 gap-y-1">
      <label htmlFor={id} className="font-semibold" style={{ color: "var(--text-dim)" }}>
        {label}
      </label>
      <SelectField
        id={id}
        value={value}
        onChange={(event) => onChange(event.target.value)}
        className="w-full rounded-lg py-1.5 pl-3 pr-8 text-sm"
        wrapperClassName="w-60 max-w-full"
        chevronSize={14}
      >
        <option value="">{you ? `${you} (you)` : "This profile (you)"}</option>
        {others.map((other) => (
          <option key={other.id} value={other.id} disabled={!readableHere(other)}>
            {optionLabel(other)}
          </option>
        ))}
      </SelectField>
    </span>
  );
}

function SectionTile({ section, setupProfileId }: { section: TvSection; setupProfileId: string | null }) {
  return (
    <li>
      <Link
        to={tvLink({ section: section.id }, section.scope === "profile" ? setupProfileId : null)}
        className="glass-row flex h-full items-center gap-3 rounded-2xl border p-3.5 transition-[background-color,border-color,transform] duration-base hover:border-[var(--border-strong)] active:scale-[0.98] active:duration-fast focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset"
        style={{ borderColor: "var(--border)", background: "var(--surface)" }}
      >
        <span className="flex h-9 w-9 flex-none items-center justify-center rounded-lg" style={{ background: "var(--surface-strong)", color: "var(--text-mute)" }}>
          {section.icon}
        </span>
        <span className="min-w-0 flex-1">
          <span className="block truncate text-sm font-semibold" style={{ color: "var(--text)" }}>{section.title}</span>
          <span className="mt-0.5 block text-xs leading-snug" style={{ color: "var(--text-mute)" }}>{section.blurb}</span>
        </span>
        <ChevronRight size={16} className="flex-none" style={{ color: "var(--text-mute)" }} />
      </Link>
    </li>
  );
}

/**
 * A `?profile=` link opened before the account's profiles have loaded: the
 * section waits rather than showing (and saving to) the open profile.
 */
function ProfileWait({ failed, onRetry }: { failed: boolean; onRetry: () => void }) {
  if (!failed) {
    return (
      <p role="status" className="text-sm" style={{ color: "var(--text-mute)" }}>
        Loading profiles…
      </p>
    );
  }
  return (
    <div role="alert" className="flex flex-wrap items-center gap-3 text-sm" style={{ color: "var(--text-dim)" }}>
      <span>Couldn&apos;t load this account&apos;s profiles.</span>
      <button type="button" className="btn-secondary btn-sm" onClick={onRetry}>
        Try again
      </button>
    </div>
  );
}

/** What changes when one profile sets up another's TV. */
function SetupNote({ profile }: { profile: Profile }) {
  const name = profile.name;
  return (
    <p className="mb-4 flex items-start gap-2 rounded-xl border px-3 py-2 text-sm" style={{ borderColor: "var(--border)", color: "var(--text-dim)" }}>
      <Monitor size={16} className="mt-0.5 shrink-0" aria-hidden="true" />
      <span>
        You&apos;re setting up {name}&apos;s TV. Changes save to {name}&apos;s profile and reach their TVs on the next
        sync.{isKidsProfile(profile) && " Their parental limits still decide what shows."}
      </span>
    </p>
  );
}

/**
 * `/tv`: the TVs signed in to this account, with the pairing box in the empty
 * state, then what the open profile looks like on them. `?section=<id>` opens
 * one section, as Settings does.
 */
export function TvPage() {
  const [searchParams, setSearchParams] = useSearchParams();
  const sectionId = searchParams.get("section");
  const { section: current, canonicalId, unknown } = resolveTvSection(sectionId);
  const openProfile = useContext(ProfileContext)?.profile ?? null;

  // The account's other profiles, any of which can be set up from here.
  const [others, setOthers] = useState<Profile[]>([]);
  const [profilesState, setProfilesState] = useState<"loading" | "ready" | "failed">("loading");
  const [profilesAttempt, setProfilesAttempt] = useState(0);
  useEffect(() => {
    let live = true;
    api.getProfiles().then(
      ({ profiles }) => {
        if (!live) return;
        setOthers(profiles.filter((p) => p.id !== openProfile?.id));
        setProfilesState("ready");
      },
      () => {
        // No picker: the open profile's TV is still here.
        if (live) setProfilesState("failed");
      }
    );
    return () => {
      live = false;
    };
  }, [openProfile?.id, profilesAttempt]);
  const retryProfiles = () => {
    setProfilesState("loading");
    setProfilesAttempt((n) => n + 1);
  };
  const requested = searchParams.get("profile");
  const chosen = others.find((p) => p.id === requested && readableHere(p)) ?? null;
  // Asked for a profile that can't be checked yet: nothing falls back to the
  // open one meanwhile, and links keep the request.
  const waiting = requested !== null && requested !== openProfile?.id && profilesState !== "ready";
  const setupProfile = chosen ?? (waiting ? null : openProfile);
  const setupProfileId = chosen?.id ?? (waiting ? requested : null);
  const profileName = setupProfile?.name;
  const chooseProfile = (id: string) => {
    const next = new URLSearchParams(searchParams);
    if (id) next.set("profile", id);
    else next.delete("profile");
    setSearchParams(next);
  };
  const tvProfile = { profile: setupProfile, isActive: chosen === null };
  const profileSections = TV_SECTIONS.filter((s) => s.scope === "profile");
  const accountSections = TV_SECTIONS.filter((s) => s.scope === "account");

  // A pick moves focus to the section's heading, as in Settings; arriving by
  // link is not a pick.
  // Back from a section, focus goes to the page's title: the "TV" link that
  // was pressed is gone, and the pathname didn't change, so the shell won't
  // move it either.
  const headingRef = useRef<HTMLHeadingElement>(null);
  // #1052: focus moves only when the open section actually changed. The first
  // effect run — which StrictMode doubles — records where we are instead, so
  // the page's title is never focused (and never outlined) on load.
  const lastSectionId = useRef<string | null | undefined>(undefined);
  useEffect(() => {
    const id = current?.id ?? null;
    if (lastSectionId.current === undefined) {
      lastSectionId.current = id;
      return;
    }
    if (lastSectionId.current === id) return;
    lastSectionId.current = id;
    if (current) {
      headingRef.current?.focus();
    } else {
      const title = document.getElementById(HUB_TITLE_ID);
      if (title) {
        title.tabIndex = -1;
        title.focus();
      }
    }
  }, [current]);

  // #1051: a short name or a prefix-less id resolved to a real section; put
  // its id in the address so links and shares land on it directly.
  useEffect(() => {
    if (!canonicalId) return;
    setSearchParams(
      (current) => {
        const next = new URLSearchParams(current);
        next.set("section", canonicalId);
        return next;
      },
      { replace: true }
    );
  }, [canonicalId, setSearchParams]);

  // #1051: an unknown `?section=` shows the hub with a notice that says so;
  // a dismissal only counts for the address that caused it.
  const [dismissedFor, setDismissedFor] = useState<string | null>(null);

  if (current) {
    const headingId = `tv-section-${current.id}`;
    return (
      <PageFrame className="space-y-4">
        <Link
          to={tvLink({}, setupProfileId)}
          className="inline-flex items-center gap-1 rounded-lg py-1 text-sm font-medium text-accent-text focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
        >
          <ChevronLeft size={16} /> TV
        </Link>
        <section
          aria-labelledby={headingId}
          className="glass-panel content-in rounded-2xl border p-5 shadow-e1 sm:p-6"
          style={{ borderColor: "var(--border)", background: "var(--surface)" }}
        >
          <header className="mb-5 flex flex-wrap items-center gap-3">
            <span className="flex h-9 w-9 flex-none items-center justify-center rounded-lg" style={{ background: "var(--surface-strong)", color: "var(--text-mute)" }}>
              {current.icon}
            </span>
            <h1 id={headingId} ref={headingRef} tabIndex={-1} className={`min-w-0 flex-1 focus:outline-none ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>
              {current.title}
            </h1>
            {current.scope === "profile" && others.length > 0 ? (
              <div className="w-full basis-full text-xs">
                <SetupProfilePicker
                  label="Applies to:"
                  you={openProfile?.name ?? null}
                  others={others}
                  value={setupProfileId ?? ""}
                  onChange={chooseProfile}
                />
              </div>
            ) : (
              <p className="w-full basis-full text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>
                <span className="font-semibold" style={{ color: "var(--text-dim)" }}>Applies to: </span>
                {current.scope === "profile"
                  ? waiting
                    ? "The chosen profile"
                    : profileName
                    ? `This profile (${profileName})`
                    : "This profile"
                  : "Your account: every profile"}
              </p>
            )}
          </header>
          {current.scope === "profile" && chosen && <SetupNote profile={chosen} />}
          {/* Keyed by profile: a section's unsaved edits and loaded state belong to one profile. */}
          {current.scope === "profile" && waiting ? (
            <ProfileWait failed={profilesState === "failed"} onRetry={retryProfiles} />
          ) : (
            <TvProfileContext.Provider value={tvProfile}>
              <div key={setupProfile?.id ?? "none"}>{current.content}</div>
            </TvProfileContext.Provider>
          )}
        </section>
      </PageFrame>
    );
  }

  return (
    <PageFrame className="space-y-8">
      <PageHeader
        title="TV"
        titleId={HUB_TITLE_ID}
        className=""
        summary={<p>The Fetch app on your TV: which ones are signed in, and what each profile sees there.</p>}
      />

      {/* #1051: an unknown `?section=` lands on the hub; say so, closably. */}
      {unknown && dismissedFor !== sectionId && (
        <div
          role="status"
          className="flex items-start justify-between gap-3 rounded-2xl border px-4 py-3 text-sm"
          style={{ borderColor: "var(--border)", background: "var(--surface)", color: "var(--text)" }}
        >
          <p className="min-w-0">That section doesn't exist.</p>
          <button
            type="button"
            onClick={() => setDismissedFor(sectionId)}
            aria-label="Dismiss notice"
            className="tap-target -mr-1 -mt-0.5 flex h-8 w-8 flex-none items-center justify-center rounded-full transition-colors hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
            style={{ color: "var(--text-mute)" }}
          >
            <X className="h-4 w-4" />
          </button>
        </div>
      )}

      {/* The guided way through, for a new TV or computer (#1045): the tiles
          below are each one part of it, for changing later. */}
      <section
        aria-labelledby="tv-setup"
        className="flex flex-wrap items-center gap-4 rounded-2xl border p-4 sm:p-5"
        style={{ borderColor: "var(--border)", background: "var(--surface)" }}
      >
        <span
          aria-hidden="true"
          className="flex h-11 w-11 flex-none items-center justify-center rounded-2xl"
          style={{ background: "var(--surface-strong)", color: "rgb(var(--accent-rgb))" }}
        >
          <Wand2 size={22} />
        </span>
        <div className="min-w-0 flex-1 basis-56">
          <h2 id="tv-setup" className="text-base font-semibold" style={{ color: "var(--text)" }}>
            Set up your TV or computer
          </h2>
          <p className="mt-0.5 text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
            Pair it, then its sources, metadata keys and look, step by step as on the device.
          </p>
        </div>
        <Link to="/tv/setup" className="btn-primary">
          Start setup <ChevronRight size={16} />
        </Link>
      </section>

      {/* Ask a helper: someone else's TV, by the code it shows under Get help. */}
      <section
        aria-labelledby="tv-help"
        className="flex flex-wrap items-center gap-3 rounded-2xl border px-4 py-3"
        style={{ borderColor: "var(--border)", background: "var(--surface)" }}
      >
        <LifeBuoy size={20} aria-hidden="true" className="flex-none" style={{ color: "var(--text-mute)" }} />
        <div className="min-w-0 flex-1 basis-56">
          <h2 id="tv-help" className="text-sm font-semibold" style={{ color: "var(--text)" }}>
            Help someone else&apos;s TV
          </h2>
          <p className="mt-0.5 text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>
            They press Get help under Check everything on their TV, and read you the code.
          </p>
        </div>
        <Link to="/help" className="btn-secondary btn-sm">
          Type a code <ChevronRight size={14} />
        </Link>
      </section>

      {/* Share my setup: this profile's addons and settings as a link for a
          friend's own Fetch website, and the other end of one. */}
      <section
        aria-labelledby="tv-share-setup"
        className="flex flex-wrap items-center gap-3 rounded-2xl border px-4 py-3"
        style={{ borderColor: "var(--border)", background: "var(--surface)" }}
      >
        <Share2 size={20} aria-hidden="true" className="flex-none" style={{ color: "var(--text-mute)" }} />
        <div className="min-w-0 flex-1 basis-56">
          <h2 id="tv-share-setup" className="text-sm font-semibold" style={{ color: "var(--text)" }}>
            Share your setup with a friend
          </h2>
          <p className="mt-0.5 text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>
            Send your addons and TV settings as a link, or add a setup someone sent you.
          </p>
        </div>
        <div className="flex flex-wrap gap-2">
          <Link to="/share-setup" className="btn-secondary btn-sm">
            Share my setup <ChevronRight size={14} />
          </Link>
          <Link to="/import-setup" className="btn-secondary btn-sm">
            Import a setup <ChevronRight size={14} />
          </Link>
        </div>
      </section>

      <section aria-labelledby="tv-devices" className="space-y-3">
        <h2 id="tv-devices" className={SECTION_TITLE} style={{ color: "var(--text)" }}>Your TVs</h2>
        <DevicesSettings />
      </section>

      <section aria-labelledby="tv-profile" className="space-y-3">
        <div>
          <h2 id="tv-profile" className={SECTION_TITLE} style={{ color: "var(--text)" }}>
            {profileName ? `${profileName} on the TV` : "This profile on the TV"}
          </h2>
          <p className="mt-1 text-sm" style={{ color: "var(--text-mute)" }}>
            Each profile has its own Home screen, addons, look and playback settings.
          </p>
          {others.length > 0 && (
            <div className="mt-3 text-sm">
              <SetupProfilePicker you={openProfile?.name ?? null} others={others} value={setupProfileId ?? ""} onChange={chooseProfile} />
            </div>
          )}
        </div>
        {chosen && <SetupNote profile={chosen} />}
        {waiting && profilesState === "failed" && <ProfileWait failed onRetry={retryProfiles} />}
        <ul className="grid gap-2.5 sm:grid-cols-2 xl:grid-cols-3">
          {profileSections.map((section) => <SectionTile key={section.id} section={section} setupProfileId={setupProfileId} />)}
        </ul>
      </section>

      <section aria-labelledby="tv-account" className="space-y-3">
        <h2 id="tv-account" className={SECTION_TITLE} style={{ color: "var(--text)" }}>Every profile</h2>
        <ul className="grid gap-2.5 sm:grid-cols-2 xl:grid-cols-3">
          {accountSections.map((section) => <SectionTile key={section.id} section={section} setupProfileId={null} />)}
        </ul>
      </section>
    </PageFrame>
  );
}
