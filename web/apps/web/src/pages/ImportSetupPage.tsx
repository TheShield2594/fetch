import { type FormEvent, useEffect, useId, useMemo, useRef, useState } from "react";
import { Link, useSearchParams } from "react-router";
import { AlertCircle, ArrowRight, ChevronLeft, Download } from "lucide-react";
import { mergeImportedHomeFolders } from "@fetch/shared/home-folders";
import type { TvSettingsDocument } from "@fetch/shared/tv-settings";
import { api, ApiError, type Profile, runtimeConfig, type TvAddon } from "../api";
import { type OpenedSetupShare, setupSharesApi } from "../api/setupShares";
import { DotSpinner } from "../components/DotSpinner";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { SelectField } from "../components/SelectField";
import { SECTION_TITLE } from "../components/typography";
import { formatShareExpiry, isKidsProfile, readableHere } from "../utils/setupShare";
import { userMessage } from "../utils/userMessage";

const dim = { color: "var(--text-dim)" } as const;
const hint = { color: "var(--text-mute)" } as const;

const plural = (count: number, word: string) => `${count} ${word}${count === 1 ? "" : "s"}`;

/** How long a lockout lasts, rounded up so the wait it names is never too short. */
const waitFor = (seconds: number | undefined) => {
  if (!seconds || !Number.isFinite(seconds)) return "a few minutes";
  if (seconds <= 60) return "a minute";
  return `${Math.ceil(seconds / 60)} minutes`;
};

/** The sentence for a link the server couldn't open. Its own words, except for a lockout, which names the wait. */
export function openErrorMessage(err: unknown): string {
  if (err instanceof ApiError && err.status === 429) {
    return `Too many wrong links. Wait ${waitFor(err.retryAfterSec)} and try again.`;
  }
  return userMessage(err, "Couldn't open that link. Try again in a moment.");
}

/**
 * The profile whose addons `profile`'s TVs run: its own, or the main profile's
 * (the account's oldest, first as the server lists them) when it is set to use
 * those.
 */
export function addonsProfileFor(profile: Profile, all: Profile[]): Profile {
  const main = all[0];
  return profile.usesPrimaryAddons && main ? main : profile;
}

/** Why a profile can't be picked to import into, or null when it can. */
function lockedReason(profile: Profile): string | null {
  return readableHere(profile) ? null : "has a PIN";
}

type ImportResult = {
  addons: number;
  /** Addons the server couldn't add: down, or out of its reach. */
  failed: string[];
  /** Addons still turned away by the server's rate limit after waiting for it. */
  limited: string[];
  settings: boolean;
  /** Home folder rows added or brought up to date. */
  homeFolderRows: number;
};

/** Tries of one addon the server's rate limit turns away before it is left for later. */
export const IMPORT_RATE_LIMIT_TRIES = 3;

/** How long to wait on a 429: what the server said, within reason, or a few seconds. */
function rateLimitWaitMs(retryAfterSec: number | undefined): number {
  const seconds = retryAfterSec !== undefined && Number.isFinite(retryAfterSec) && retryAfterSec > 0 ? retryAfterSec : 5;
  return Math.min(seconds, 65) * 1000;
}

/**
 * Someone's shared addons onto one of this account's profiles: each is added
 * after the ones it has, one at a time, so nothing installed or changed
 * meanwhile elsewhere is lost (one already there is left as it is); and the
 * settings, when chosen, replace its TV settings. The settings save takes the
 * stored version and retries once on a 412, as Copy my setup does.
 */
export async function applySharedSetup({
  share,
  addonUrls,
  useSettings,
  homeFolderIds = new Set(),
  profileId,
  addonsProfileId,
  wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
}: {
  share: OpenedSetupShare;
  /** The chosen addons' addresses. */
  addonUrls: ReadonlySet<string>;
  useSettings: boolean;
  /**
   * The chosen Home folder rows. They go on the profile open on this website,
   * the only one whose Home folders this website saves, beside the rows it has:
   * one with the same id is brought up to date.
   */
  homeFolderIds?: ReadonlySet<string>;
  profileId: string;
  /** Where the profile's addons are kept: the main profile's id when it uses those. */
  addonsProfileId: string;
  /** How a wait for the server's rate limit is spent; a test passes its own. */
  wait?: (ms: number) => Promise<void>;
}): Promise<ImportResult> {
  let added = 0;
  const failed: string[] = [];
  const limited: string[] = [];
  const wanted = share.addons.filter((addon) => addonUrls.has(addon.manifestUrl));
  for (const addon of wanted) {
    for (let tries = 1; ; tries++) {
      try {
        await api.addTvAddon(addonsProfileId, addon.manifestUrl);
        added += 1;
      } catch (err) {
        // Already installed: nothing to add.
        if (err instanceof ApiError && err.status === 409) break;
        // The server takes only so many additions a minute, fewer than a
        // share can hold: wait as long as it says, then go on.
        if (err instanceof ApiError && err.status === 429) {
          if (tries < IMPORT_RATE_LIMIT_TRIES) {
            await wait(rateLimitWaitMs(err.retryAfterSec));
            continue;
          }
          limited.push(addon.name);
          break;
        }
        failed.push(addon.name);
      }
      break;
    }
  }

  const settings = useSettings ? share.settings : null;
  if (settings) {
    const save = async () => {
      const { version } = await api.getTvSettings(profileId);
      await api.saveTvSettings(profileId, settings as TvSettingsDocument, version);
    };
    try {
      await save();
    } catch (err) {
      // A TV saved in between (412): this is a replace, so take its new
      // version and save over it once more.
      if (!(err instanceof ApiError && err.status === 412)) throw err;
      await save();
    }
  }
  const rows = (share.homeFolders ?? []).filter((row) => homeFolderIds.has(row.id));
  if (rows.length > 0) {
    const save = async () => {
      const { collections, version } = await api.getCollections();
      await api.saveCollections(mergeImportedHomeFolders(collections, rows, "add"), version);
    };
    try {
      await save();
    } catch (err) {
      // A TV saved its folders in between (412): read them again and add to those.
      if (!(err instanceof ApiError && err.status === 412)) throw err;
      await save();
    }
  }
  return { addons: added, failed, limited, settings: settings !== null, homeFolderRows: rows.length };
}

/** "Added 3 addons and their settings to Sam. Your TVs pick it up in a few seconds." */
function doneMessage(result: ImportResult, profile: Profile, addonsProfile: Profile): string {
  if (result.failed.length === 0 && result.limited.length === 0) return addedMessage(result, profile, addonsProfile);
  const missed = [
    result.failed.length > 0
      ? `${result.failed.join(", ")} couldn't be added: the addon may be down, or this server can't reach it.`
      : null,
    result.limited.length > 0
      ? `${result.limited.join(", ")} ${result.limited.length === 1 ? "wasn't" : "weren't"} added yet: this server takes only so many at once. Import again in a minute to add ${result.limited.length === 1 ? "it" : "them"}.`
      : null,
  ]
    .filter((part) => part !== null)
    .join(" ");
  if (result.addons === 0 && !result.settings && result.homeFolderRows === 0) return missed;
  return `${addedMessage(result, profile, addonsProfile)} ${missed}`;
}

function addedMessage(
  result: { addons: number; settings: boolean; homeFolderRows?: number },
  profile: Profile,
  addonsProfile: Profile
): string {
  const rows = result.homeFolderRows ?? 0;
  const folders = rows > 0 ? ` Added ${plural(rows, "Home folder row")} to ${profile.name}.` : "";
  if (rows > 0 && result.addons === 0 && !result.settings) {
    return `Added ${plural(rows, "Home folder row")} to ${profile.name}. Your TVs pick it up in a few seconds.`;
  }
  return addedOnly(result, profile, addonsProfile, folders);
}

function addedOnly(result: { addons: number; settings: boolean }, profile: Profile, addonsProfile: Profile, folders: string): string {
  const addons = plural(result.addons, "addon");
  const shared = addonsProfile.id !== profile.id;
  let what: string;
  if (result.addons > 0 && result.settings) {
    what = shared
      ? `Added ${addons} to ${addonsProfile.name}, which ${profile.name} uses, and their settings to ${profile.name}.`
      : `Added ${addons} and their settings to ${profile.name}.`;
  } else if (result.addons > 0) {
    what = shared ? `Added ${addons} to ${addonsProfile.name}, which ${profile.name} uses.` : `Added ${addons} to ${profile.name}.`;
  } else if (result.settings) {
    what = `Added their settings to ${profile.name}.`;
  } else {
    return `Nothing new to add: ${profile.name} already has these.`;
  }
  return `${what}${folders} Your TVs pick it up in a few seconds.`;
}

/**
 * `/import-setup`: a setup someone shared (Share my setup), opened from its
 * link or code and added to one of this account's profiles. The link may be
 * from another Fetch website: this website's server asks that one.
 */
export function ImportSetupPage() {
  const [searchParams] = useSearchParams();
  const initialLink = searchParams.get("link") ?? "";
  const [link, setLink] = useState(initialLink);
  const [opening, setOpening] = useState(false);
  const [openError, setOpenError] = useState<string | null>(null);
  const [share, setShare] = useState<OpenedSetupShare | null>(null);
  const linkId = useId();
  const linkErrorId = useId();

  const open = async (raw: string) => {
    if (!raw.trim()) {
      setOpenError("Paste the link they sent you, or type its code.");
      return;
    }
    setOpening(true);
    setOpenError(null);
    setShare(null);
    try {
      const { share: opened } = await setupSharesApi.openSetupShare(raw.trim());
      setShare(opened);
    } catch (err) {
      setOpenError(openErrorMessage(err));
    } finally {
      setOpening(false);
    }
  };

  // Arrived from a shared setup's page: open it straight away, once (a wrong
  // link counts towards the lockout, so not twice under StrictMode either).
  const openedInitial = useRef(false);
  useEffect(() => {
    if (openedInitial.current || !initialLink.trim()) return;
    openedInitial.current = true;
    void open(initialLink);
  }, [initialLink]);

  const submit = (event: FormEvent) => {
    event.preventDefault();
    void open(link);
  };

  return (
    <PageFrame className="space-y-8">
      <div className="space-y-3">
        <Link to="/tv" className="inline-flex items-center gap-1 text-sm" style={dim}>
          <ChevronLeft size={14} aria-hidden="true" /> TV
        </Link>
        <PageHeader title="Import a setup" className="" />
        <p className="max-w-prose text-sm leading-relaxed [text-wrap:pretty]" style={dim}>
          Someone shared their addons, Home folders or TV settings with you. Paste the link they sent, even if it&apos;s from another
          Fetch website, and choose what to add to which profile.
        </p>
      </div>

      <form onSubmit={submit} className="flex max-w-2xl flex-col gap-2" noValidate>
        <label htmlFor={linkId} className="text-sm font-semibold" style={{ color: "var(--text)" }}>
          Link or code
        </label>
        <div className="flex flex-wrap gap-2">
          <input
            id={linkId}
            type="text"
            value={link}
            onChange={(event) => {
              setLink(event.target.value);
              if (openError) setOpenError(null);
            }}
            placeholder="https://… or ABCD-EFGH-JKMN"
            autoComplete="off"
            autoCapitalize="off"
            autoCorrect="off"
            spellCheck={false}
            aria-invalid={openError ? true : undefined}
            aria-describedby={openError ? linkErrorId : undefined}
            className="field-control min-w-0 flex-1 basis-64 rounded-xl border px-4 py-2.5 text-sm"
            style={{ borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-1)" }}
          />
          <button type="submit" disabled={opening} className="btn-primary">
            {opening ? <DotSpinner size={16} /> : <ArrowRight size={16} aria-hidden="true" />} Open
          </button>
        </div>
        {openError && (
          <p id={linkErrorId} role="alert" className="flex items-center gap-1.5 text-sm text-danger">
            <AlertCircle size={15} aria-hidden="true" /> {openError}
          </p>
        )}
      </form>

      {share && <ImportForm share={share} />}
    </PageFrame>
  );
}

function ImportForm({ share }: { share: OpenedSetupShare }) {
  const [profiles, setProfiles] = useState<Profile[] | null>(null);
  const [profilesError, setProfilesError] = useState<string | null>(null);
  const [targetId, setTargetId] = useState("");
  // What the chosen profile already has, for the addons profile it was read for.
  const [installedFor, setInstalledFor] = useState<{ id: string; urls: Set<string> | null; error: string | null } | null>(
    null
  );
  const [reload, setReload] = useState(0);
  // Every addon in the link starts ticked; already-installed ones are skipped when applied.
  const [chosen, setChosen] = useState<Set<string>>(() => new Set(share.addons.map((addon) => addon.manifestUrl)));
  // Off until chosen: it replaces this profile's TV settings.
  const [useSettings, setUseSettings] = useState(false);
  // Every shared folder row starts ticked.
  const [chosenRows, setChosenRows] = useState<Set<string>>(() => new Set((share.homeFolders ?? []).map((row) => row.id)));
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState("");
  const selectId = useId();

  useEffect(() => {
    let live = true;
    api.getProfiles().then(
      ({ profiles: list }) => {
        if (!live) return;
        setProfiles(list);
        const open = list.find((p) => p.id === runtimeConfig.getProfileId() && !isKidsProfile(p) && !lockedReason(p));
        const first = list.find((p) => !isKidsProfile(p) && !lockedReason(p));
        setTargetId((open ?? first)?.id ?? "");
      },
      (err: unknown) => {
        if (live) setProfilesError(userMessage(err, "Couldn't load your profiles."));
      }
    );
    return () => {
      live = false;
    };
  }, []);

  const offered = useMemo(() => profiles?.filter((p) => !isKidsProfile(p)) ?? [], [profiles]);
  const target = offered.find((p) => p.id === targetId) ?? null;
  const addonsProfile = target && profiles ? addonsProfileFor(target, profiles) : null;
  // Its addons are another profile's, behind a PIN this browser hasn't been
  // given: its settings can still be added, its addons can't.
  const addonsLocked = addonsProfile !== null && !readableHere(addonsProfile);
  const addonsProfileId = addonsProfile && !addonsLocked ? addonsProfile.id : "";

  useEffect(() => {
    if (!addonsProfileId || share.addons.length === 0) return;
    let live = true;
    api.getTvAddons(addonsProfileId).then(
      ({ addons }: { addons: TvAddon[] }) => {
        if (live) setInstalledFor({ id: addonsProfileId, urls: new Set(addons.map((a) => a.manifestUrl)), error: null });
      },
      (err: unknown) => {
        const error = userMessage(err, "Couldn't check which addons this profile already has.");
        if (live) setInstalledFor({ id: addonsProfileId, urls: null, error });
      }
    );
    return () => {
      live = false;
    };
  }, [addonsProfileId, share.addons.length, reload]);

  const current = installedFor?.id === addonsProfileId ? installedFor : null;
  const installedError = current?.error ?? null;
  const isInstalled = (url: string) => current?.urls?.has(url) === true;
  const addable = addonsLocked
    ? []
    : share.addons.filter((addon) => chosen.has(addon.manifestUrl) && !isInstalled(addon.manifestUrl));
  const settingsChosen = share.settings !== null && useSettings;
  const sharedRows = share.homeFolders ?? [];
  // Home folders are saved for the profile open on this website only.
  const foldersHere = target !== null && target.id === runtimeConfig.getProfileId();
  const rowsChosen = foldersHere ? sharedRows.filter((row) => chosenRows.has(row.id)) : [];

  const apply = async () => {
    if (!target || !addonsProfile) return;
    if (addable.length === 0 && !settingsChosen && rowsChosen.length === 0) {
      setError("Pick at least one addon, Home folder row, or their TV settings.");
      return;
    }
    setBusy(true);
    setError(null);
    setDone("");
    try {
      const result = await applySharedSetup({
        share,
        addonUrls: new Set(addable.map((addon) => addon.manifestUrl)),
        useSettings: settingsChosen,
        homeFolderIds: new Set(rowsChosen.map((row) => row.id)),
        profileId: target.id,
        addonsProfileId: addonsProfile.id,
      });
      setDone(doneMessage(result, target, addonsProfile));
      setReload((n) => n + 1);
    } catch (err) {
      setError(userMessage(err, "Couldn't add it. Nothing may have changed, or only the addons did."));
    } finally {
      setBusy(false);
    }
  };

  return (
    <section aria-labelledby="import-whats-in" className="max-w-2xl space-y-5">
      <div>
        <h2 id="import-whats-in" className={SECTION_TITLE} style={{ color: "var(--text)" }}>
          {share.label || "Someone"}&apos;s setup
        </h2>
        <p className="mt-1 text-xs" style={hint}>
          {share.fromThisWebsite ? "Shared on this website" : "Shared from another Fetch website"} · the link works until{" "}
          {formatShareExpiry(share.expiresAt)}
        </p>
      </div>

      {profilesError ? (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} aria-hidden="true" /> {profilesError}
        </p>
      ) : !profiles ? (
        <p className="flex items-center gap-2 text-sm" style={dim}>
          <DotSpinner size={16} /> Loading your profiles…
        </p>
      ) : offered.length === 0 ? (
        <p className="text-sm" style={dim}>
          There&apos;s no grown-up&apos;s profile to add it to.
        </p>
      ) : (
        <div className="flex max-w-xs flex-col gap-1">
          <label htmlFor={selectId} className="text-xs font-semibold" style={dim}>
            Add to
          </label>
          <SelectField
            id={selectId}
            value={targetId}
            onChange={(event) => {
              setTargetId(event.target.value);
              setDone("");
              setError(null);
            }}
            disabled={busy}
            className="w-full rounded-xl px-4 py-2.5 text-sm"
            wrapperClassName="w-full"
            chevronSize={16}
          >
            {targetId === "" && <option value="">Choose a profile</option>}
            {offered.map((p) => {
              const reason = lockedReason(p);
              return (
                <option key={p.id} value={p.id} disabled={reason !== null}>
                  {reason ? `${p.name} (${reason})` : p.name}
                </option>
              );
            })}
          </SelectField>
          {offered.some((p) => lockedReason(p)) && (
            <p className="text-xs" style={hint}>
              To add to a profile with a PIN, open that profile on this website first.
            </p>
          )}
        </div>
      )}

      {share.addons.length > 0 && (
        <fieldset className="space-y-2">
          <legend className="text-sm font-semibold" style={{ color: "var(--text)" }}>
            Addons
          </legend>
          {target && addonsProfile && addonsLocked ? (
            <p className="text-xs" style={hint}>
              {target.name} uses {addonsProfile.name}&apos;s addons, which has a PIN. To add these, open{" "}
              {addonsProfile.name} on this website first.
            </p>
          ) : (
            target &&
            addonsProfile &&
            addonsProfile.id !== target.id && (
              <p className="text-xs" style={hint}>
                These go on {addonsProfile.name}&apos;s addons, which {target.name} uses.
              </p>
            )
          )}
          {installedError && (
            <p role="alert" className="text-xs text-danger">
              {installedError}
            </p>
          )}
          <ul className="space-y-1.5">
            {share.addons.map((addon) => {
              const already = isInstalled(addon.manifestUrl);
              return (
                <li key={addon.manifestUrl}>
                  <label
                    className="flex items-center gap-3 rounded-xl border px-3 py-2 text-sm"
                    style={{ borderColor: "var(--border)", color: already ? "var(--text-mute)" : "var(--text)" }}
                  >
                    <input
                      type="checkbox"
                      className="checkbox-control"
                      checked={!already && !addonsLocked && chosen.has(addon.manifestUrl)}
                      disabled={already || busy || addonsLocked}
                      onChange={(event) =>
                        setChosen((current) => {
                          const next = new Set(current);
                          if (event.target.checked) next.add(addon.manifestUrl);
                          else next.delete(addon.manifestUrl);
                          return next;
                        })
                      }
                    />
                    <span className="min-w-0 flex-1">{addon.name}</span>
                    {already && <span className="text-xs">Already installed</span>}
                  </label>
                </li>
              );
            })}
          </ul>
        </fieldset>
      )}

      {sharedRows.length > 0 && (
        <fieldset className="space-y-2">
          <legend className="text-sm font-semibold" style={{ color: "var(--text)" }}>
            Home folders
          </legend>
          <p className="text-xs" style={hint}>
            {foldersHere || !target
              ? "Added beside your own folder rows. A row you already had from them is brought up to date."
              : `Home folders go on the profile open on this website. To add these to ${target.name}, switch to ${target.name} first.`}
          </p>
          <ul className="space-y-1.5">
            {sharedRows.map((row) => (
              <li key={row.id}>
                <label
                  className="flex items-center gap-3 rounded-xl border px-3 py-2 text-sm"
                  style={{ borderColor: "var(--border)", color: foldersHere ? "var(--text)" : "var(--text-mute)" }}
                >
                  <input
                    type="checkbox"
                    className="checkbox-control"
                    checked={foldersHere && chosenRows.has(row.id)}
                    disabled={busy || !foldersHere}
                    onChange={(event) =>
                      setChosenRows((current) => {
                        const next = new Set(current);
                        if (event.target.checked) next.add(row.id);
                        else next.delete(row.id);
                        return next;
                      })
                    }
                  />
                  <span className="min-w-0 flex-1">{row.title || "Untitled row"}</span>
                  <span className="text-xs" style={hint}>
                    {plural(row.folders.length, "folder")}
                  </span>
                </label>
              </li>
            ))}
          </ul>
        </fieldset>
      )}

      {share.settings !== null && (
        <label className="flex items-start gap-3 text-sm" style={{ color: "var(--text)" }}>
          <input
            type="checkbox"
            className="checkbox-control mt-0.5"
            checked={useSettings}
            disabled={busy}
            onChange={(event) => setUseSettings(event.target.checked)}
          />
          <span>
            Use their TV settings
            <span className="block text-xs" style={hint}>
              This replaces {target ? `${target.name}'s` : "the profile's"} TV settings: theme, subtitles, playback. Watch
              history and lists stay as they are.
            </span>
          </span>
        </label>
      )}

      {error && (
        <p role="alert" className="flex items-center gap-1.5 text-sm text-danger">
          <AlertCircle size={15} aria-hidden="true" /> {error}
        </p>
      )}
      <button type="button" className="btn-primary" disabled={busy || !target} onClick={() => void apply()}>
        {busy ? <DotSpinner size={16} /> : <Download size={16} aria-hidden="true" />} Add
      </button>
      <p aria-live="polite" className="text-sm text-success">
        {done}
      </p>
    </section>
  );
}
