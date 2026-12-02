import { type FormEvent, useEffect, useId, useRef, useState } from "react";
import { AlertCircle, Check, Trash2 } from "lucide-react";
import { DotSpinner } from "../DotSpinner";
import { api, ApiError, type ProviderKeyNames } from "../../api";
import { useProfile } from "../../hooks/useProfile";
import { useTransientFlag } from "../../hooks/useTransientFlag";
import { StatusBadge } from "../settings/StatusBadge";
import { errorMessage, inputClass, inputStyle, labelClass, labelStyle, rowClass, rowStyle } from "./reorder";

/**
 * The keys a TV or computer asks for in its own Metadata step, by the names the
 * devices store them under (`FetchProviderKeys` in the apps' shared code).
 */
export const DEVICE_KEYS: { name: string; label: string; help: string; href: string; hrefLabel: string }[] = [
  {
    name: "tmdb_api_key",
    label: "TMDB API key",
    help: "Artwork, cast and episode details on the device.",
    href: "https://www.themoviedb.org/settings/api",
    hrefLabel: "themoviedb.org",
  },
  {
    name: "mdblist_api_key",
    label: "MDBList API key",
    help: "Ratings from IMDb, Rotten Tomatoes and others on detail pages.",
    href: "https://mdblist.com/preferences/",
    hrefLabel: "mdblist.com",
  },
  {
    name: "animeskip_client_id",
    label: "Anime-Skip client id",
    help: "Skip intros and recaps in anime.",
    href: "https://www.anime-skip.com/account",
    hrefLabel: "anime-skip.com",
  },
  {
    name: "introdb_api_key",
    label: "IntroDB API key",
    help: "Intro and recap times for the Skip button.",
    href: "https://introdb.app",
    hrefLabel: "introdb.app",
  },
];

function KeyRow({
  entry,
  set,
  disabled,
  onChange,
}: {
  entry: (typeof DEVICE_KEYS)[number];
  set: boolean;
  disabled: boolean;
  onChange: (change: { set?: Record<string, string>; remove?: string[] }) => Promise<void>;
}) {
  const inputId = useId();
  const helpId = useId();
  const [value, setValue] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useTransientFlag();

  const run = async (change: { set?: Record<string, string>; remove?: string[] }) => {
    setBusy(true);
    setError(null);
    try {
      await onChange(change);
      // Only what was sent: a key typed while it saved stays to be saved.
      if (change.set) setValue((current) => (current.trim() === change.set![entry.name] ? "" : current));
      if (change.set) setSaved(true);
    } catch (err) {
      setError(errorMessage(err, `Couldn't save the ${entry.label}.`));
    } finally {
      setBusy(false);
    }
  };

  const save = (event: FormEvent) => {
    event.preventDefault();
    if (value.trim()) void run({ set: { [entry.name]: value.trim() } });
  };

  return (
    <li className={rowClass} style={rowStyle}>
      <form onSubmit={save} className="space-y-2">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <label htmlFor={inputId} className={`${labelClass} mb-0 text-sm`} style={{ color: "var(--text)" }}>
            {entry.label}
          </label>
          <StatusBadge ok={set} label={set ? "Set" : "Not set"} />
        </div>
        <p id={helpId} className="text-xs leading-relaxed" style={labelStyle}>
          {entry.help} Get one at{" "}
          <a
            href={entry.href}
            target="_blank"
            rel="noopener noreferrer"
            className="text-accent-text underline underline-offset-2 hover:decoration-2"
          >
            {entry.hrefLabel}
          </a>
          .
        </p>
        <div className="flex flex-wrap gap-2">
          {/* A password field so the key isn't left on screen, but never
              offered to a password manager: it isn't this site's password. */}
          <input
            id={inputId}
            type="password"
            value={value}
            onChange={(e) => {
              setValue(e.target.value);
              setError(null);
            }}
            autoComplete="off"
            data-1p-ignore
            data-lpignore="true"
            data-bwignore
            spellCheck={false}
            aria-describedby={helpId}
            placeholder={set ? "Paste a new key to replace it" : "Paste the key"}
            disabled={disabled}
            className={`${inputClass} min-w-0 flex-1`}
            style={inputStyle}
          />
          <button type="submit" disabled={disabled || busy || !value.trim()} className={`btn-primary btn-sm ${saved ? "btn-saved" : ""}`}>
            {busy ? <DotSpinner size={14} /> : <Check size={14} />} {saved ? "Saved" : set ? "Replace" : "Save"}
          </button>
          {set && (
            <button
              type="button"
              disabled={disabled || busy}
              onClick={() => void run({ remove: [entry.name] })}
              className="btn-secondary btn-sm"
              aria-label={`Remove the ${entry.label}`}
            >
              <Trash2 size={14} /> Remove
            </button>
          )}
        </div>
        {error && (
          <p role="alert" className="flex items-center gap-1.5 text-xs text-danger">
            <AlertCircle size={13} /> {error}
          </p>
        )}
      </form>
    </li>
  );
}

/**
 * The API keys a profile's TVs and computers use, typed in here once instead
 * of on each device's remote. Write-only: the website is told which are set,
 * never what they are, and the devices pick a new one up on their next sync.
 */
export function ProviderKeysSettings() {
  const { profile } = useProfile();
  const profileId = profile?.id ?? null;
  const [names, setNamesState] = useState<ProviderKeyNames | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  // True while a read is out: the first on mount, and each "Check again".
  const [checking, setChecking] = useState(true);
  const [loadAttempt, setLoadAttempt] = useState(0);
  /**
   * The stored keys can't be read (the server's encryption key changed). Kept
   * apart from the names, whatever order answers come back in: any answer
   * that says so sets it, and only a read that started after the last such
   * answer — "Check again" — can clear it, so neither a save already on its
   * way nor the first read can turn the rows back on.
   */
  const [unreadable, setUnreadable] = useState(false);
  const unreadableMarks = useRef(0);
  const markUnreadable = () => {
    unreadableMarks.current += 1;
    setUnreadable(true);
  };

  // Answers can arrive out of order (the first read, and saves from several
  // rows): only a newer version replaces the names shown.
  const setNames = (next: ProviderKeyNames) =>
    setNamesState((current) => (current === null || next.version >= current.version ? next : current));

  useEffect(() => {
    if (!profileId) return;
    let cancelled = false;
    const marksAtStart = unreadableMarks.current;
    api.getProviderKeyNames(profileId).then(
      (result) => {
        if (cancelled) return;
        if (!result.readable) {
          unreadableMarks.current += 1;
          setUnreadable(true);
        } else if (unreadableMarks.current === marksAtStart) {
          // Nothing has said "unreadable" since this read started, so its answer stands.
          setUnreadable(false);
        }
        setNamesState((current) => (current === null || result.version >= current.version ? result : current));
        setLoadError(null);
        setChecking(false);
      },
      (err: unknown) => {
        if (cancelled) return;
        setLoadError(errorMessage(err, "Couldn't check which keys are set."));
        setChecking(false);
      }
    );
    return () => {
      cancelled = true;
    };
  }, [profileId, loadAttempt]);

  if (!profileId) {
    return (
      <p className="text-sm" style={{ color: "var(--text-dim)" }}>
        Choose a profile to set its devices&apos; keys.
      </p>
    );
  }

  const change = async (body: { set?: Record<string, string>; remove?: string[] }) => {
    try {
      const result = await api.updateProviderKeys(profileId, body);
      if (!result.readable) markUnreadable();
      setNames(result);
    } catch (err) {
      if (err instanceof ApiError && err.code === "provider_keys_unreadable") markUnreadable();
      throw err;
    }
  };

  const setNamesList = new Set(names?.names ?? []);

  return (
    <div className="space-y-3">
      {loadError && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {loadError}
        </p>
      )}
      {unreadable && (
        <p role="status" className="flex items-start gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
          <AlertCircle size={16} className="mt-0.5 flex-none text-danger" />
          The keys saved for this profile can&apos;t be read since the server&apos;s encryption key changed. Open Fetch
          on one of its TVs or computers so it saves them again, then check again here.
        </p>
      )}
      {(unreadable || loadError) && (
        <button
          type="button"
          className="btn-secondary btn-sm"
          disabled={checking}
          onClick={() => {
            setChecking(true);
            setLoadAttempt((n) => n + 1);
          }}
        >
          {checking ? <DotSpinner size={14} /> : null} Check again
        </button>
      )}
      <ul className="space-y-2" aria-label="Device API keys">
        {DEVICE_KEYS.map((entry) => (
          <KeyRow
            key={entry.name}
            entry={entry}
            set={setNamesList.has(entry.name)}
            disabled={unreadable}
            onChange={change}
          />
        ))}
      </ul>
    </div>
  );
}
